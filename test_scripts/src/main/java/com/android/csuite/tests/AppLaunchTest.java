/*
 * Copyright (C) 2021 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.csuite.tests;

import com.android.csuite.core.DeviceUtils.DeviceUtilsException;
import com.android.tradefed.config.Option;
import com.android.tradefed.device.DeviceNotAvailableException;
import com.android.tradefed.log.LogUtil.CLog;
import com.android.tradefed.result.InputStreamSource;
import com.android.tradefed.util.GCSFileDownloader;
import com.android.tradefed.util.RunUtil;

import org.json.JSONException;
import org.junit.Assert;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/** A test that verifies that a single app can be successfully launched. */
public class AppLaunchTest extends BaseAppCompatTest {

    @Option(
            name = "enable-gemini-validation",
            description = "Whether to run Gemini validation on app launch.")
    protected boolean mEnableGeminiValidation = false;

    @Option(
            name = "gemini-api-key",
            description = "Gemini API key. If not set, the GEMINI_API_KEY env var is used.")
    protected String mGeminiApiKey = null;

    @Option(
            name = "gemini-api-key-file",
            description =
                    "A file or GCS path (gs://...) containing the Gemini API key. If set, this"
                            + " overrides gemini-api-key and the environment variable.")
    protected String mGeminiApiKeyFile = null;

    @Option(
            name = "gemini-model",
            description = "Gemini model version. If not set, the GEMINI_MODEL env var is used.")
    protected String mGeminiModel = null;

    /** Implements the specific app launch logic. */
    @Override
    protected void performAppLaunch() throws DeviceNotAvailableException {
        try {
            // TODO(jelenacvetic): Remove this option once this method is tested.
            if (mColdAppLaunch) {
                mDeviceUtils.coldLaunchPackage(mPackageName);
            } else {
                mDeviceUtils.launchPackage(mPackageName);
            }
        } catch (DeviceUtilsException e) {
            Assert.fail("Failed to launch package " + mPackageName + ": " + e.getMessage());
        }

        CLog.d("Waiting %s milliseconds for the app to launch fully.", mAppLaunchTimeoutMs);
        RunUtil.getDefault().sleep(mAppLaunchTimeoutMs);
    }

    @Override
    protected void performPostLaunchActions() throws DeviceNotAvailableException {
        if (!mEnableGeminiValidation) {
            return;
        }

        CLog.d("Running Gemini validation for package: %s.", mPackageName);

        File screenshotFile;
        try {
            screenshotFile = takeScreenshot();
        } catch (IOException e) {
            Assert.fail("Failed to take screenshot: " + e.getMessage());
            return;
        }

        if (screenshotFile == null) {
            Assert.fail("Failed to take screenshot.");
            return;
        }

        String effectiveApiKey = mGeminiApiKey;
        if (mGeminiApiKeyFile != null) {
            File keyFile = null;
            boolean isTemp = false;
            CLog.i("Gemini API key file path: %s", mGeminiApiKeyFile);
            if (mGeminiApiKeyFile.startsWith("gs://")) {
                try {
                    GCSFileDownloader downloader = new GCSFileDownloader();
                    keyFile = downloader.downloadFile(mGeminiApiKeyFile);
                    isTemp = true;
                } catch (Exception e) {
                    Assert.fail("Failed to download Gemini API key from GCS: " + e.getMessage());
                    return;
                }
            } else {
                keyFile = new File(mGeminiApiKeyFile);
            }
            CLog.i("Resolved Gemini API key file: %s", keyFile.getAbsolutePath());

            if (keyFile != null) {
                try {
                    effectiveApiKey = new String(Files.readAllBytes(keyFile.toPath())).trim();
                } catch (IOException e) {
                    Assert.fail("Failed to read Gemini API key from file: " + e.getMessage());
                    return;
                } finally {
                    if (isTemp) {
                        keyFile.delete();
                    }
                }
            }
        }

        try {
            String maskedKey = "null";
            if (effectiveApiKey != null) {
                int len = effectiveApiKey.length();
                if (len > 10) {
                    maskedKey =
                            effectiveApiKey.substring(0, 5)
                                    + "...["
                                    + len
                                    + "]..."
                                    + effectiveApiKey.substring(len - 5);
                } else {
                    maskedKey = "length: " + len;
                }
            }
            CLog.i("Gemini API key: %s", maskedKey);

            long startTimeMs = System.currentTimeMillis();
            GeminiValidator.GeminiResult result =
                    GeminiValidator.evaluateScreenshot(
                            screenshotFile, effectiveApiKey, mGeminiModel);
            long endTimeMs = System.currentTimeMillis();
            CLog.i("Gemini evaluation took %d ms", endTimeMs - startTimeMs);

            if ("ERROR".equals(result.status)) {
                Assert.fail("Gemini detected compatibility issues: " + result.reason);
            } else if (!"OK".equals(result.status)) {
                Assert.fail(
                        "Gemini evaluation returned unexpected status: "
                                + result.status
                                + ". Reason: "
                                + result.reason);
            }
        } catch (IOException | JSONException e) {
            Assert.fail("Gemini validation failed: " + e.getMessage());
        } finally {
            screenshotFile.delete();
        }
    }

    private File takeScreenshot() throws DeviceNotAvailableException, IOException {
        try (InputStreamSource screenSource = getDevice().getScreenshot()) {
            if (screenSource == null) {
                return null;
            }
            File tempFile = File.createTempFile("csuite_screenshot_" + mPackageName, ".png");
            Files.copy(
                    screenSource.createInputStream(),
                    tempFile.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return tempFile;
        }
    }
}
