#include <jni.h>
#include <string>
#include <vector>
#include <algorithm>
#include <android/log.h>
#include <opencv2/opencv.hpp>
#include <opencv2/stitching.hpp>
#include <opencv2/stitching/warpers.hpp>
#include <opencv2/stitching/detail/matchers.hpp>
#include <opencv2/stitching/detail/motion_estimators.hpp>
#include <opencv2/stitching/detail/exposure_compensate.hpp>
#include <opencv2/stitching/detail/seam_finders.hpp>
#include <opencv2/stitching/detail/blenders.hpp>

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "Photo360Stitcher", __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "Photo360Stitcher", __VA_ARGS__)

static void notifyProgress(JNIEnv* env, jobject callback, jmethodID mid, const char* stage, int pct) {
    if (!callback || !mid) return;
    jstring jStage = env->NewStringUTF(stage);
    env->CallVoidMethod(callback, mid, jStage, pct);
    env->DeleteLocalRef(jStage);
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_com_photo360_camera_stitching_ImageQualityAnalyzer_nativeAnalyzeTile(
    JNIEnv* env,
    jobject /* thiz */,
    jstring imagePath
) {
    jdoubleArray out = env->NewDoubleArray(5);
    double metrics[5] = {0.0, 0.0, 0.0, 0.0, 0.0};

    const char* cPath = env->GetStringUTFChars(imagePath, nullptr);
    cv::Mat gray = cv::imread(cPath, cv::IMREAD_GRAYSCALE);
    env->ReleaseStringUTFChars(imagePath, cPath);

    if (!gray.empty()) {
        if (gray.cols > 1024) {
            double s = 1024.0 / gray.cols;
            cv::resize(gray, gray, cv::Size(), s, s, cv::INTER_AREA);
        }

        // 1. Blur via Laplacian variance
        cv::Mat lap;
        cv::Laplacian(gray, lap, CV_64F);
        cv::Scalar meanLap, stdLap;
        cv::meanStdDev(lap, meanLap, stdLap);
        metrics[0] = stdLap[0] * stdLap[0];

        // 2. Mean luminance & dark/bright clipping
        cv::Scalar meanLuma = cv::mean(gray);
        metrics[1] = meanLuma[0];

        int total = gray.rows * gray.cols;
        int darkCount = cv::countNonZero(gray < 15);
        int brightCount = cv::countNonZero(gray > 245);
        metrics[2] = total > 0 ? static_cast<double>(darkCount) / total : 0.0;
        metrics[3] = total > 0 ? static_cast<double>(brightCount) / total : 0.0;

        // 3. ORB feature count
        std::vector<cv::KeyPoint> kps;
        cv::Ptr<cv::ORB> orb = cv::ORB::create(1000);
        orb->detect(gray, kps);
        metrics[4] = static_cast<double>(kps.size());
    }

    env->SetDoubleArrayRegion(out, 0, 5, metrics);
    return out;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_photo360_camera_stitching_OpenCVStitchingEngine_nativeStitchSpherical(
    JNIEnv* env,
    jobject /* thiz */,
    jobjectArray imagePaths,
    jstring outputPath,
    jstring diagnosticPngPath,
    jint targetWidth,
    jint jpegQuality,
    jboolean useFeatherFallback,
    jobject progressCallback
) {
    jmethodID progressMid = nullptr;
    if (progressCallback != nullptr) {
        jclass cls = env->GetObjectClass(progressCallback);
        progressMid = env->GetMethodID(cls, "onStageProgress", "(Ljava/lang/String;I)V");
        env->DeleteLocalRef(cls);
    }

    jsize count = env->GetArrayLength(imagePaths);
    if (count < 2) {
        return env->NewStringUTF("ERROR: At least 2 overlapping images are required.");
    }

    notifyProgress(env, progressCallback, progressMid, "Loading & Resizing Tiles", 10);

    std::vector<cv::Mat> images;
    images.reserve(count);
    int maxTileDim = targetWidth >= 8192 ? 2048 : 1600;

    for (jsize i = 0; i < count; ++i) {
        auto jPath = (jstring) env->GetObjectArrayElement(imagePaths, i);
        const char* cPath = env->GetStringUTFChars(jPath, nullptr);
        cv::Mat img = cv::imread(cPath, cv::IMREAD_COLOR);
        env->ReleaseStringUTFChars(jPath, cPath);
        env->DeleteLocalRef(jPath);

        if (img.empty()) {
            return env->NewStringUTF("ERROR: Failed to decode one or more captured tiles.");
        }
        if (img.cols > maxTileDim) {
            double scale = static_cast<double>(maxTileDim) / img.cols;
            cv::resize(img, img, cv::Size(), scale, scale, cv::INTER_AREA);
        }
        images.push_back(std::move(img));
    }

    notifyProgress(env, progressCallback, progressMid, "ORB Feature Matching & Pose Estimation", 35);

    cv::Ptr<cv::Stitcher> stitcher = cv::Stitcher::create(cv::Stitcher::PANORAMA);
    stitcher->setRegistrationResol(0.5);
    stitcher->setSeamEstimationResol(0.1);
    stitcher->setCompositingResol(cv::Stitcher::ORIG_RESOL);
    stitcher->setPanoConfidenceThresh(0.6);
    stitcher->setFeaturesFinder(cv::ORB::create(2000));
    stitcher->setFeaturesMatcher(cv::makePtr<cv::detail::BestOf2NearestMatcher>(false, 0.3f));
    stitcher->setBundleAdjuster(cv::makePtr<cv::detail::BundleAdjusterRay>());
    stitcher->setWaveCorrection(true);
    stitcher->setWaveCorrectKind(cv::detail::WAVE_CORRECT_HORIZ);
    stitcher->setWarper(cv::makePtr<cv::SphericalWarper>());
    stitcher->setExposureCompensator(cv::makePtr<cv::detail::GainCompensator>());

    try {
        stitcher->setSeamFinder(
            cv::makePtr<cv::detail::GraphCutSeamFinder>(cv::detail::GraphCutSeamFinderBase::COST_COLOR)
        );
    } catch (...) {
        stitcher->setSeamFinder(cv::makePtr<cv::detail::DpSeamFinder>());
    }

    if (useFeatherFallback) {
        stitcher->setBlender(cv::makePtr<cv::detail::FeatherBlender>());
    } else {
        stitcher->setBlender(cv::makePtr<cv::detail::MultiBandBlender>(false, 5));
    }

    notifyProgress(env, progressCallback, progressMid, "Warping, Seam Optimization & Blending", 65);

    cv::Mat pano;
    cv::Stitcher::Status status = stitcher->stitch(images, pano);
    images.clear(); // Release tile Mats immediately to free native RAM

    if (status != cv::Stitcher::OK || pano.empty()) {
        std::string msg = "ERROR: OpenCV Stitcher failed with status " + std::to_string(static_cast<int>(status));
        LOGE("%s", msg.c_str());
        return env->NewStringUTF(msg.c_str());
    }

    notifyProgress(env, progressCallback, progressMid, "Exporting 2:1 Equirectangular Panorama", 90);

    int outW = targetWidth > 0 ? targetWidth : 4096;
    int outH = outW / 2;
    cv::Mat equirect(outH, outW, pano.type(), cv::Scalar(0, 0, 0));

    double scale = std::min(static_cast<double>(outW) / pano.cols, static_cast<double>(outH) / pano.rows);
    cv::Mat resized;
    cv::resize(pano, resized, cv::Size(), scale, scale, cv::INTER_LINEAR);
    pano.release();

    int xOff = (outW - resized.cols) / 2;
    int yOff = (outH - resized.rows) / 2;
    resized.copyTo(equirect(cv::Rect(xOff, yOff, resized.cols, resized.rows)));
    resized.release();

    // Optional PNG diagnostic output (1024x512)
    if (diagnosticPngPath != nullptr) {
        const char* cDiag = env->GetStringUTFChars(diagnosticPngPath, nullptr);
        if (cDiag != nullptr && cDiag[0] != '\0') {
            cv::Mat diag;
            cv::resize(equirect, diag, cv::Size(1024, 512), 0, 0, cv::INTER_AREA);
            cv::imwrite(cDiag, diag);
        }
        env->ReleaseStringUTFChars(diagnosticPngPath, cDiag);
    }

    const char* cOut = env->GetStringUTFChars(outputPath, nullptr);
    int q = std::clamp(static_cast<int>(jpegQuality), 50, 100);
    std::vector<int> params = {cv::IMWRITE_JPEG_QUALITY, q};
    bool ok = cv::imwrite(cOut, equirect, params);
    env->ReleaseStringUTFChars(outputPath, cOut);
    equirect.release();

    if (!ok) {
        return env->NewStringUTF("ERROR: Failed to write equirectangular JPEG.");
    }

    notifyProgress(env, progressCallback, progressMid, "Complete", 100);
    LOGI("Stitched %dx%d equirectangular JPEG from %d tiles", outW, outH, count);
    return env->NewStringUTF("OK");
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_com_photo360_camera_stitching_PanoramaQualityAnalyzer_nativeValidatePanorama(
    JNIEnv* env,
    jobject /* thiz */,
    jstring panoPath,
    jstring diagnosticOutPath
) {
    // Returns double[7]:
    // [0] seamClosureMae (0..255, lower is better)
    // [1] blackFraction (0..1)
    // [2] zenithBlackFraction (0..1)
    // [3] nadirBlackFraction (0..1)
    // [4] exposureColumnStd (0..128)
    // [5] colorDeltaStd (0..128)
    // [6] horizonTiltDeg (deg)
    jdoubleArray out = env->NewDoubleArray(7);
    double metrics[7] = {255.0, 1.0, 1.0, 1.0, 128.0, 128.0, 0.0};

    const char* cPath = env->GetStringUTFChars(panoPath, nullptr);
    cv::Mat img = cv::imread(cPath, cv::IMREAD_COLOR);
    env->ReleaseStringUTFChars(panoPath, cPath);

    if (!img.empty()) {
        // Downscale to 2048x1024 for fast, bounded-memory QA analysis
        cv::Mat work;
        if (img.cols > 2048) {
            cv::resize(img, work, cv::Size(2048, 1024), 0, 0, cv::INTER_AREA);
        } else {
            work = img;
        }
        img.release();

        int W = work.cols;
        int H = work.rows;

        // 1. 0°/360° vertical seam discontinuity (column 0 vs column W-1)
        cv::Mat leftCol = work.col(0);
        cv::Mat rightCol = work.col(W - 1);
        cv::Mat seamDiff;
        cv::absdiff(leftCol, rightCol, seamDiff);
        cv::Scalar seamMean = cv::mean(seamDiff);
        metrics[0] = (seamMean[0] + seamMean[1] + seamMean[2]) / 3.0;

        // 2. Missing coverage / black pixels (all channels < 6)
        cv::Mat gray;
        cv::cvtColor(work, gray, cv::COLOR_BGR2GRAY);
        cv::Mat blackMask = (gray < 6);
        int totalPx = W * H;
        metrics[1] = totalPx > 0 ? static_cast<double>(cv::countNonZero(blackMask)) / totalPx : 1.0;

        // 3. Zenith (top 10%) and Nadir (bottom 10%) black fractions
        int poleH = std::max(1, H / 10);
        cv::Mat zenithMask = blackMask(cv::Rect(0, 0, W, poleH));
        cv::Mat nadirMask = blackMask(cv::Rect(0, H - poleH, W, poleH));
        metrics[2] = static_cast<double>(cv::countNonZero(zenithMask)) / (W * poleH);
        metrics[3] = static_cast<double>(cv::countNonZero(nadirMask)) / (W * poleH);

        // 4. Exposure & color consistency across 16 horizontal slices
        std::vector<double> sliceLuma;
        std::vector<double> sliceChroma;
        cv::Mat lab;
        cv::cvtColor(work, lab, cv::COLOR_BGR2Lab);
        int sliceW = std::max(1, W / 16);
        for (int i = 0; i < 16; ++i) {
            cv::Rect r(i * sliceW, H / 4, std::min(sliceW, W - i * sliceW), H / 2);
            cv::Scalar m = cv::mean(lab(r));
            sliceLuma.push_back(m[0]);
            sliceChroma.push_back(std::hypot(m[1] - 128.0, m[2] - 128.0));
        }
        cv::Scalar lMean, lStd, cMean, cStd;
        cv::meanStdDev(sliceLuma, lMean, lStd);
        cv::meanStdDev(sliceChroma, cMean, cStd);
        metrics[4] = lStd[0];
        metrics[5] = cStd[0];

        // 5. Horizon tilt estimate near equator band
        cv::Mat eqBand = gray(cv::Rect(0, H * 3 / 8, W, H / 4));
        cv::Mat edges;
        cv::Canny(eqBand, edges, 50, 150);
        std::vector<cv::Vec4i> lines;
        cv::HoughLinesP(edges, lines, 1, CV_PI / 180.0, 80, W / 12.0, 20.0);
        if (!lines.empty()) {
            std::vector<double> angles;
            for (const auto& l : lines) {
                double ang = std::atan2(static_cast<double>(l[3] - l[1]), static_cast<double>(l[2] - l[0])) * 180.0 / CV_PI;
                if (std::abs(ang) < 20.0) angles.push_back(ang);
            }
            if (!angles.empty()) {
                std::nth_element(angles.begin(), angles.begin() + angles.size() / 2, angles.end());
                metrics[6] = angles[angles.size() / 2];
            }
        }

        // 6. Diagnostic image highlighting black gaps in red & 0/360 seam in yellow
        if (diagnosticOutPath != nullptr) {
            const char* cDiag = env->GetStringUTFChars(diagnosticOutPath, nullptr);
            if (cDiag != nullptr && cDiag[0] != '\0') {
                cv::Mat diag = work.clone();
                diag.setTo(cv::Scalar(0, 0, 255), blackMask);
                cv::line(diag, cv::Point(0, 0), cv::Point(0, H - 1), cv::Scalar(0, 255, 255), 3);
                cv::line(diag, cv::Point(W - 1, 0), cv::Point(W - 1, H - 1), cv::Scalar(0, 255, 255), 3);
                cv::Mat smallDiag;
                cv::resize(diag, smallDiag, cv::Size(1024, 512), 0, 0, cv::INTER_AREA);
                cv::imwrite(cDiag, smallDiag);
            }
            env->ReleaseStringUTFChars(diagnosticOutPath, cDiag);
        }
    }

    env->SetDoubleArrayRegion(out, 0, 7, metrics);
    return out;
}
