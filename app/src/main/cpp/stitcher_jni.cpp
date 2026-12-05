#include <jni.h>
#include <string>
#include <vector>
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

extern "C" JNIEXPORT jstring JNICALL
Java_com_photo360_camera_stitching_OpenCVStitchingEngine_nativeStitchSpherical(
    JNIEnv* env,
    jobject /* thiz */,
    jobjectArray imagePaths,
    jstring outputPath,
    jint targetWidth
) {
    jsize count = env->GetArrayLength(imagePaths);
    if (count < 2) {
        return env->NewStringUTF("ERROR: At least 2 overlapping images are required to stitch.");
    }

    std::vector<cv::Mat> images;
    images.reserve(count);

    for (jsize i = 0; i < count; ++i) {
        auto jPath = (jstring) env->GetObjectArrayElement(imagePaths, i);
        const char* cPath = env->GetStringUTFChars(jPath, nullptr);
        cv::Mat img = cv::imread(cPath, cv::IMREAD_COLOR);
        env->ReleaseStringUTFChars(jPath, cPath);
        env->DeleteLocalRef(jPath);

        if (img.empty()) {
            LOGE("Failed to load image at index %d", i);
            return env->NewStringUTF("ERROR: Failed to decode one or more captured tiles.");
        }
        // Downscale oversized camera frames for mobile memory budget while preserving detail
        if (img.cols > 1920) {
            double scale = 1920.0 / img.cols;
            cv::resize(img, img, cv::Size(), scale, scale, cv::INTER_AREA);
        }
        images.push_back(img);
    }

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
    stitcher->setSeamFinder(cv::makePtr<cv::detail::GraphCutSeamFinder>(cv::detail::GraphCutSeamFinderBase::COST_COLOR));
    stitcher->setBlender(cv::makePtr<cv::detail::MultiBandBlender>(false, 5));

    cv::Mat pano;
    cv::Stitcher::Status status = stitcher->stitch(images, pano);

    if (status != cv::Stitcher::OK || pano.empty()) {
        std::string msg = "ERROR: OpenCV Stitcher failed with status code " + std::to_string(static_cast<int>(status));
        LOGE("%s", msg.c_str());
        return env->NewStringUTF(msg.c_str());
    }

    // Enforce 2:1 equirectangular canvas (targetWidth x targetWidth/2)
    int outW = targetWidth > 0 ? targetWidth : 4096;
    int outH = outW / 2;
    cv::Mat equirect(outH, outW, pano.type(), cv::Scalar(0, 0, 0));

    double scale = std::min(static_cast<double>(outW) / pano.cols, static_cast<double>(outH) / pano.rows);
    cv::Mat resized;
    cv::resize(pano, resized, cv::Size(), scale, scale, cv::INTER_LINEAR);

    int xOff = (outW - resized.cols) / 2;
    int yOff = (outH - resized.rows) / 2;
    resized.copyTo(equirect(cv::Rect(xOff, yOff, resized.cols, resized.rows)));

    const char* cOut = env->GetStringUTFChars(outputPath, nullptr);
    std::vector<int> params = {cv::IMWRITE_JPEG_QUALITY, 92};
    bool ok = cv::imwrite(cOut, equirect, params);
    env->ReleaseStringUTFChars(outputPath, cOut);

    if (!ok) {
        return env->NewStringUTF("ERROR: Failed to write equirectangular JPEG output.");
    }

    LOGI("Stitched equirectangular panorama (%dx%d) from %d tiles", outW, outH, count);
    return env->NewStringUTF("OK");
}
