/*
 * Copyright (C) 2026 The Android Open Source Project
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

package com.android.csuite.core;

import com.android.csuite.core.DeviceUtils.DeviceUtilsException;
import com.android.tradefed.device.DeviceNotAvailableException;
import com.android.tradefed.device.ITestDevice;
import com.android.tradefed.log.LogUtil.CLog;
import com.android.tradefed.util.CommandResult;
import com.android.tradefed.util.CommandStatus;
import com.android.tradefed.util.IRunUtil;
import com.android.tradefed.util.RunUtil;

import com.google.common.annotations.VisibleForTesting;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * A utility class to automate the installation of apps directly from Google Play Store.
 *
 * <p>Used for sideload-protected applications that block non-store installations (e.g. Play
 * Integrity checks or pairip protections).
 */
public class PlayStoreInstaller {
    public static final String PLAY_STORE_PACKAGE = "com.android.vending";
    public static final int DEFAULT_INSTALL_TIMEOUT_SEC = 300;
    public static final int DEFAULT_MAX_RETRIES = 3;

    private static final String DUMP_PATH = "/data/local/tmp/csuite_playstore_uidump.xml";
    private static final Pattern BOUNDS_PATTERN =
            Pattern.compile("\\[(\\d+),(\\d+)\\]\\[(\\d+),(\\d+)\\]");

    // Standard buttons to click for initiating installation
    private static final List<String> INSTALL_BUTTON_TEXTS =
            Arrays.asList("install", "update", "install for free");

    // Indicators that installation/download is currently in progress
    private static final List<String> IN_PROGRESS_TEXTS =
            Arrays.asList(
                    "cancel",
                    "installing",
                    "installing…",
                    "downloading",
                    "downloading…",
                    "pending",
                    "pending…",
                    "pause");

    // Indicators that app is already installed
    private static final List<String> INSTALLED_BUTTON_TEXTS =
            Arrays.asList("open", "play", "uninstall");

    // Dialog / popup dismissal buttons
    private static final List<String> POPUP_ACCEPT_OR_DISMISS_TEXTS =
            Arrays.asList(
                    "skip",
                    "no thanks",
                    "not now",
                    "dismiss",
                    "install anyway",
                    "accept",
                    "agree",
                    "i agree",
                    "allow",
                    "ok",
                    "got it",
                    "close",
                    "download now",
                    "now",
                    "now (data charges may apply)",
                    "over any network",
                    "continue");

    // Pattern matching price strings and purchase indicators across currencies
    private static final Pattern PRICE_PATTERN =
            Pattern.compile(
                    "(?i)(?:^|\\s)"
                            + "(?:[$£€¥₩₹₽₺₪฿₫₦₱₲₵₴₸֏؋]|US\\$|CA\\$|AU\\$|NZ\\$|HK\\$|NT\\$"
                            + "|SG\\$|MX\\$|CLP\\$|COP\\$|R\\$|Rs\\.?|RM|Rp|CHF|S/\\.?|USD|EUR"
                            + "|GBP|CAD|AUD|NZD|HKD|TWD|SGD|BRL|RUB|KRW|SEK|NOK|DKK|PLN|TRY"
                            + "|INR|JPY|CNY|ZAR)"
                            + "\\s*\\d+(?:[.,\\s]\\d+)*|"
                            + "(?:^|\\s)\\d+(?:[.,\\s]\\d+)*\\s*"
                            + "(?:[$£€¥₩₹₽₺₪฿₫₦₱₲₵₴₸֏؋]|USD|EUR|GBP|CAD|AUD|CHF|kr\\.?|zł|TL"
                            + "|руб\\.?|lei|din\\.?|KM|kn|Ft|грн)"
                            + "(?:$|\\s)|"
                            + "^(?:buy|purchase)(?:\\s+(?:app|for|now))?(?:\\s+.*)?$");

    // Common resource IDs for popup/dialog buttons in Play Store and Android system
    private static final List<String> POPUP_BUTTON_RES_IDS =
            Arrays.asList(
                    "android:id/button1",
                    "android:id/button2",
                    "com.android.vending:id/continue_button",
                    "com.android.vending:id/positive_button",
                    "com.android.vending:id/negative_button",
                    "com.android.vending:id/left_button",
                    "com.android.vending:id/right_button");

    private final ITestDevice mDevice;
    private final IRunUtil mRunUtil;
    private final DeviceUtils mDeviceUtils;

    /** Represents the bounds of a UI element on screen. */
    public static class Rect {
        public final int left;
        public final int top;
        public final int right;
        public final int bottom;

        public Rect(int left, int top, int right, int bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        /**
         * Returns the horizontal center of the rectangle.
         *
         * @return The horizontal center coordinate.
         */
        public int centerX() {
            return (left + right) / 2;
        }

        /**
         * Returns the vertical center of the rectangle.
         *
         * @return The vertical center coordinate.
         */
        public int centerY() {
            return (top + bottom) / 2;
        }

        /**
         * Returns the width of the rectangle.
         *
         * @return The width of the rectangle.
         */
        public int width() {
            return right - left;
        }

        /**
         * Returns the height of the rectangle.
         *
         * @return The height of the rectangle.
         */
        public int height() {
            return bottom - top;
        }

        @Override
        public String toString() {
            return String.format("[%d,%d][%d,%d]", left, top, right, bottom);
        }
    }

    /** Represents a parsed node from UI hierarchy. */
    public static class UiNode {
        public final String text;
        public final String contentDesc;
        public final String resourceId;
        public final String className;
        public final String packageName;
        public final boolean clickable;
        public final boolean enabled;
        public final Rect bounds;

        public UiNode(
                String text,
                String contentDesc,
                String resourceId,
                String className,
                String packageName,
                boolean clickable,
                boolean enabled,
                Rect bounds) {
            this.text = text != null ? text : "";
            this.contentDesc = contentDesc != null ? contentDesc : "";
            this.resourceId = resourceId != null ? resourceId : "";
            this.className = className != null ? className : "";
            this.packageName = packageName != null ? packageName : "";
            this.clickable = clickable;
            this.enabled = enabled;
            this.bounds = bounds;
        }

        /**
         * Returns the horizontal center coordinate of the node's bounds, or 0 if bounds are null.
         *
         * @return The horizontal center coordinate.
         */
        public int getCenterX() {
            return bounds != null ? bounds.centerX() : 0;
        }

        /**
         * Returns the vertical center coordinate of the node's bounds, or 0 if bounds are null.
         *
         * @return The vertical center coordinate.
         */
        public int getCenterY() {
            return bounds != null ? bounds.centerY() : 0;
        }

        @Override
        public String toString() {
            return String.format(
                    "UiNode{text='%s', desc='%s', id='%s', bounds=%s, clickable=%b}",
                    text, contentDesc, resourceId, bounds, clickable);
        }
    }

    /** An exception class representing Play Store installation failures. */
    public static final class PlayStoreInstallerException extends Exception {
        public PlayStoreInstallerException(String message) {
            super(message);
        }

        public PlayStoreInstallerException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Gets a {@link PlayStoreInstaller} instance for the specified test device.
     *
     * @param device The test device.
     * @return A {@link PlayStoreInstaller} instance.
     */
    public static PlayStoreInstaller getInstance(ITestDevice device) {
        return new PlayStoreInstaller(
                device, RunUtil.getDefault(), DeviceUtils.getInstance(device));
    }

    @VisibleForTesting
    PlayStoreInstaller(ITestDevice device, IRunUtil runUtil, DeviceUtils deviceUtils) {
        this.mDevice = device;
        this.mRunUtil = runUtil;
        this.mDeviceUtils = deviceUtils;
    }

    /**
     * Installs a package from Google Play Store using the default timeout.
     *
     * @param packageName The package name of the app to install.
     * @return true if installation succeeded.
     * @throws PlayStoreInstallerException If installation failed.
     * @throws DeviceNotAvailableException If the device is lost.
     */
    public boolean install(String packageName)
            throws PlayStoreInstallerException, DeviceNotAvailableException {
        return install(packageName, DEFAULT_INSTALL_TIMEOUT_SEC, DEFAULT_MAX_RETRIES);
    }

    /**
     * Installs a package from Google Play Store with a specified timeout.
     *
     * @param packageName The package name of the app to install.
     * @param timeoutSec The timeout in seconds.
     * @return true if installation succeeded.
     * @throws PlayStoreInstallerException If installation failed.
     * @throws DeviceNotAvailableException If the device is lost.
     */
    public boolean install(String packageName, int timeoutSec)
            throws PlayStoreInstallerException, DeviceNotAvailableException {
        return install(packageName, timeoutSec, DEFAULT_MAX_RETRIES);
    }

    /**
     * Installs a package from Google Play Store with specified timeout and maximum retries.
     *
     * @param packageName The package name of the app to install.
     * @param timeoutSec The timeout in seconds.
     * @param maxRetries The maximum number of retry attempts.
     * @return true if installation succeeded.
     * @throws PlayStoreInstallerException If installation failed.
     * @throws DeviceNotAvailableException If the device is lost.
     */
    public boolean install(String packageName, int timeoutSec, int maxRetries)
            throws PlayStoreInstallerException, DeviceNotAvailableException {
        if (packageName == null || packageName.isEmpty()) {
            throw new PlayStoreInstallerException("Package name cannot be null or empty.");
        }

        int attempts = Math.max(1, maxRetries);
        Exception lastException = null;

        for (int attempt = 1; attempt <= attempts; attempt++) {
            CLog.i(
                    "Attempt %d/%d: Installing package %s from Play Store (timeout: %ds)...",
                    attempt, attempts, packageName, timeoutSec);
            try {
                if (performPlayStoreInstall(packageName, timeoutSec)) {
                    CLog.i("Successfully installed %s via Google Play Store.", packageName);
                    return true;
                }
            } catch (PlayStoreInstallerException e) {
                lastException = e;
                CLog.w("Play Store installation attempt %d failed: %s", attempt, e.getMessage());
            }

            // Cleanup before retry
            closePlayStore();
            mRunUtil.sleep(3000);
        }

        throw new PlayStoreInstallerException(
                String.format(
                        "Failed to install package %s from Google Play Store after %d attempts."
                                + " Last error: %s",
                        packageName,
                        attempts,
                        lastException != null ? lastException.getMessage() : "Unknown"),
                lastException);
    }

    private boolean performPlayStoreInstall(String packageName, int timeoutSec)
            throws PlayStoreInstallerException, DeviceNotAvailableException {
        wakeAndUnlockDevice();
        openPlayStorePage(packageName);

        long startTimeMs = System.currentTimeMillis();
        long timeoutMs = timeoutSec * 1000L;
        boolean installInitiated = false;
        int emptyDumpCount = 0;

        while (System.currentTimeMillis() - startTimeMs < timeoutMs) {
            // 1. Check if package is already installed on device
            try {
                if (mDeviceUtils.isPackageInstalled(packageName)) {
                    CLog.i("Package %s is detected as installed on device.", packageName);
                    mRunUtil.sleep(
                            5000); // Give the OS a moment to finish any background post-install
                    // optimizations
                    closePlayStore();
                    return true;
                }
            } catch (DeviceUtilsException e) {
                CLog.w("Error checking if package is installed: %s", e.getMessage());
            }

            // 2. Dump UI hierarchy
            String uiXml = dumpWindowHierarchy();
            if (uiXml == null || uiXml.isEmpty()) {
                emptyDumpCount++;
                if (emptyDumpCount > 5 && !installInitiated) {
                    CLog.d(
                            "Re-navigating to Play Store details page due to repeated empty UI"
                                    + " dumps...");
                    openPlayStorePage(packageName);
                    emptyDumpCount = 0;
                }
                mRunUtil.sleep(2000);
                continue;
            }
            emptyDumpCount = 0;

            List<UiNode> nodes = parseUiHierarchy(uiXml);

            // 3. Check for standard dialogs/popups and dismiss/accept them
            if (handlePopups(nodes)) {
                CLog.d("Dismissed or accepted a Play Store popup dialog.");
                mRunUtil.sleep(2000);
                continue;
            }

            // 4. Check if UI indicates app is installed ("Open" / "Play")
            if (hasInstalledButton(nodes)) {
                CLog.i("Play Store UI displays 'Open' / 'Play' for package %s.", packageName);
                try {
                    if (mDeviceUtils.isPackageInstalled(packageName)) {
                        closePlayStore();
                        return true;
                    }
                } catch (DeviceUtilsException e) {
                    CLog.w("Error checking installed packages: %s", e.getMessage());
                }
            }

            // 5. Check if currently downloading/installing
            if (isDownloadingOrInstalling(nodes)) {
                CLog.d("Download or installation is currently in progress for %s...", packageName);
                mRunUtil.sleep(3000);
                continue;
            }

            // 6. Look for Install / Update button
            UiNode installButton = findInstallButton(nodes);
            if (installButton != null) {
                CLog.i(
                        "Found '%s' button at (%d, %d). Tapping...",
                        installButton.text.isEmpty()
                                ? installButton.contentDesc
                                : installButton.text,
                        installButton.getCenterX(),
                        installButton.getCenterY());
                tap(installButton.getCenterX(), installButton.getCenterY());
                installInitiated = true;
                mRunUtil.sleep(3000);
                continue;
            }

            // 7. Check for fatal errors in UI (e.g. unlisted, incompatible, paid)
            String fatalError = checkForFatalErrors(nodes);
            if (fatalError != null) {
                throw new PlayStoreInstallerException(
                        String.format(
                                "Play Store reported error for package %s: %s",
                                packageName, fatalError));
            }

            // If install not initiated yet and no button found, re-open details page in case store
            // went to background
            if (!installInitiated) {
                openPlayStorePage(packageName);
            }

            mRunUtil.sleep(2000);
        }

        // Final verification check before reporting timeout
        try {
            if (mDeviceUtils.isPackageInstalled(packageName)) {
                CLog.i("Package %s is installed after loop completed.", packageName);
                closePlayStore();
                return true;
            }
        } catch (DeviceUtilsException e) {
            CLog.w("Error checking if package is installed: %s", e.getMessage());
        }

        throw new PlayStoreInstallerException(
                String.format(
                        "Timed out waiting for Play Store installation of package %s after %ds.",
                        packageName, timeoutSec));
    }

    /** Navigates to the Play Store details page for the given package. */
    public void openPlayStorePage(String packageName) throws DeviceNotAvailableException {
        CLog.d("Opening Play Store page for %s", packageName);
        CommandResult result =
                mDevice.executeShellV2Command(
                        String.format(
                                "am start -a android.intent.action.VIEW -d 'market://details?id=%s'"
                                        + " -p %s",
                                packageName, PLAY_STORE_PACKAGE));
        if (result.getStatus() != CommandStatus.SUCCESS) {
            CLog.w(
                    "Failed to open market:// URI with package, falling back to default intent: %s",
                    result.getStderr());
            mDevice.executeShellV2Command(
                    String.format(
                            "am start -a android.intent.action.VIEW -d 'market://details?id=%s'",
                            packageName));
        }
    }

    /** Closes and force-stops Google Play Store. */
    public void closePlayStore() throws DeviceNotAvailableException {
        CLog.d("Force-stopping Play Store package %s", PLAY_STORE_PACKAGE);
        mDevice.executeShellV2Command("am force-stop " + PLAY_STORE_PACKAGE);
    }

    /** Wakes the device and unlocks the screen. */
    public void wakeAndUnlockDevice() throws DeviceNotAvailableException {
        mDevice.executeShellV2Command("input keyevent KEYCODE_WAKEUP");
        mDevice.executeShellV2Command("wm dismiss-keyguard");
    }

    /** Taps on the screen at the given coordinates. */
    public void tap(int x, int y) throws DeviceNotAvailableException {
        mDevice.executeShellV2Command(String.format("input tap %d %d", x, y));
    }

    /** Dumps the active window hierarchy to XML and returns the XML string. */
    public String dumpWindowHierarchy() throws DeviceNotAvailableException {
        mDevice.executeShellV2Command("rm -f " + DUMP_PATH);
        CommandResult dumpRes = mDevice.executeShellV2Command("uiautomator dump " + DUMP_PATH);
        if (dumpRes.getStatus() != CommandStatus.SUCCESS) {
            CLog.w("uiautomator dump command failed: %s", dumpRes.getStderr());
            return null;
        }

        CommandResult catRes = mDevice.executeShellV2Command("cat " + DUMP_PATH);
        if (catRes.getStatus() != CommandStatus.SUCCESS) {
            CLog.w("Failed to read dump file: %s", catRes.getStderr());
            return null;
        }

        return catRes.getStdout();
    }

    /** Parses a UI hierarchy XML string into a list of UiNode objects. */
    public static List<UiNode> parseUiHierarchy(String xml) {
        if (xml == null || xml.isEmpty()) {
            return Collections.emptyList();
        }

        List<UiNode> nodes = new ArrayList<>();
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new InputSource(new StringReader(xml)));
            NodeList nodeList = doc.getElementsByTagName("node");

            for (int i = 0; i < nodeList.getLength(); i++) {
                Element element = (Element) nodeList.item(i);
                String text = element.getAttribute("text");
                String contentDesc = element.getAttribute("content-desc");
                String resourceId = element.getAttribute("resource-id");
                String className = element.getAttribute("class");
                String pkg = element.getAttribute("package");
                boolean clickable = Boolean.parseBoolean(element.getAttribute("clickable"));
                boolean enabled = Boolean.parseBoolean(element.getAttribute("enabled"));
                String boundsStr = element.getAttribute("bounds");
                Rect bounds = parseBounds(boundsStr);

                if (bounds != null) {
                    nodes.add(
                            new UiNode(
                                    text,
                                    contentDesc,
                                    resourceId,
                                    className,
                                    pkg,
                                    clickable,
                                    enabled,
                                    bounds));
                }
            }
        } catch (Exception e) {
            CLog.e("Failed to parse UI hierarchy XML: " + e.getMessage());
        }

        return nodes;
    }

    /** Parses boundary string formatted as [left,top][right,bottom]. */
    public static Rect parseBounds(String boundsStr) {
        if (boundsStr == null || boundsStr.isEmpty()) {
            return null;
        }
        Matcher matcher = BOUNDS_PATTERN.matcher(boundsStr);
        if (matcher.find()) {
            int left = Integer.parseInt(matcher.group(1));
            int top = Integer.parseInt(matcher.group(2));
            int right = Integer.parseInt(matcher.group(3));
            int bottom = Integer.parseInt(matcher.group(4));
            return new Rect(left, top, right, bottom);
        }
        return null;
    }

    /**
     * Checks if the given text represents a price or purchase action.
     *
     * @param text The text to evaluate.
     * @return true if the text matches a price or purchase format; false otherwise.
     */
    public static boolean isPriceText(String text) {
        if (text == null || text.trim().isEmpty()) {
            return false;
        }
        String trimmed = text.trim();
        if (trimmed.toLowerCase(Locale.ROOT).contains("in-app")) {
            return false;
        }
        return PRICE_PATTERN.matcher(trimmed).find();
    }

    /**
     * Checks if a UI node represents a price or purchase action.
     *
     * @param node The UI node to evaluate.
     * @return true if the node's text or content-desc matches a price format; false otherwise.
     */
    public static boolean isPriceNode(UiNode node) {
        if (node == null) {
            return false;
        }
        return isPriceText(node.text) || isPriceText(node.contentDesc);
    }

    /**
     * Finds a price or purchase button indicating the app requires payment to install.
     *
     * @param nodes Parsed UI nodes from the current screen.
     * @return The UI node for the price button, or null if not found.
     */
    public static UiNode findPriceButton(List<UiNode> nodes) {
        for (UiNode node : nodes) {
            if (node.bounds == null || node.bounds.width() <= 0 || node.bounds.height() <= 0) {
                continue;
            }
            if (isPriceNode(node)) {
                return node;
            }
        }
        return null;
    }

    /** Finds the Install or Update button from parsed UI nodes. */
    public static UiNode findInstallButton(List<UiNode> nodes) {
        for (UiNode node : nodes) {
            if (node.bounds == null || node.bounds.width() <= 0 || node.bounds.height() <= 0) {
                continue;
            }
            // Do not treat price or purchase buttons as install buttons
            if (isPriceNode(node)) {
                continue;
            }

            String text = node.text.toLowerCase(Locale.ROOT).trim();
            String desc = node.contentDesc.toLowerCase(Locale.ROOT).trim();

            for (String installText : INSTALL_BUTTON_TEXTS) {
                if (text.equals(installText) || desc.equals(installText)) {
                    return node;
                }
            }

            // Check resource-id and text combination
            if (node.resourceId.toLowerCase(Locale.ROOT).contains("install")) {
                if (!text.isEmpty()
                        && !IN_PROGRESS_TEXTS.contains(text)
                        && !INSTALLED_BUTTON_TEXTS.contains(text)) {
                    return node;
                }
            }
        }
        return null;
    }

    /** Checks if the UI shows the app is already installed ("Open" or "Play"). */
    public static boolean hasInstalledButton(List<UiNode> nodes) {
        for (UiNode node : nodes) {
            String text = node.text.toLowerCase(Locale.ROOT).trim();
            String desc = node.contentDesc.toLowerCase(Locale.ROOT).trim();
            for (String installedText : INSTALLED_BUTTON_TEXTS) {
                if (text.equals(installedText) || desc.equals(installedText)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Checks if the UI indicates a download or installation is actively ongoing. */
    public static boolean isDownloadingOrInstalling(List<UiNode> nodes) {
        for (UiNode node : nodes) {
            String text = node.text.toLowerCase(Locale.ROOT).trim();
            String desc = node.contentDesc.toLowerCase(Locale.ROOT).trim();
            for (String progressText : IN_PROGRESS_TEXTS) {
                if (text.equals(progressText)
                        || desc.equals(progressText)
                        || text.startsWith(progressText)) {
                    return true;
                }
            }
            if (text.contains("%") && (text.contains("of") || text.endsWith("%"))) {
                return true;
            }
        }
        return false;
    }

    /** Handles common popups and dialogs by tapping their affirmative or dismissal buttons. */
    public boolean handlePopups(List<UiNode> nodes) throws DeviceNotAvailableException {
        for (UiNode node : nodes) {
            if (node.bounds == null || node.bounds.width() <= 0 || node.bounds.height() <= 0) {
                continue;
            }
            // Do not dismiss or tap price/purchase buttons as popups
            if (isPriceNode(node)) {
                continue;
            }
            String text = node.text.toLowerCase(Locale.ROOT).trim();
            String desc = node.contentDesc.toLowerCase(Locale.ROOT).trim();

            String resId = node.resourceId;

            // Check by common resource IDs
            if (!resId.isEmpty()) {
                for (String resIdSuffix : POPUP_BUTTON_RES_IDS) {
                    if (resId.equals(resIdSuffix) || resId.endsWith(":" + resIdSuffix)) {
                        CLog.i(
                                "Dismissing popup by clicking resource-id '%s' at (%d, %d)",
                                resId, node.getCenterX(), node.getCenterY());
                        tap(node.getCenterX(), node.getCenterY());
                        return true;
                    }
                }
            }

            // Fallback to checking by text
            for (String popupText : POPUP_ACCEPT_OR_DISMISS_TEXTS) {
                if (text.equals(popupText) || desc.equals(popupText)) {
                    // Make sure it's not the main install button
                    if (INSTALL_BUTTON_TEXTS.contains(text)) {
                        continue;
                    }
                    CLog.i(
                            "Dismissing popup by clicking '%s' at (%d, %d)",
                            text, node.getCenterX(), node.getCenterY());
                    tap(node.getCenterX(), node.getCenterY());
                    return true;
                }
            }
        }
        return false;
    }

    /** Checks for fatal error messages or conditions displayed on Play Store details page. */
    public static String checkForFatalErrors(List<UiNode> nodes) {
        for (UiNode node : nodes) {
            String text = node.text.toLowerCase(Locale.ROOT).trim();
            if (text.contains("item not found")
                    || text.contains("looking for something else?")
                    || text.contains("isn't compatible with your device")
                    || text.contains("isn't available on google play on this device")
                    || text.contains("item isn't available in your country")) {
                return node.text;
            }
        }
        UiNode priceNode = findPriceButton(nodes);
        if (priceNode != null) {
            String price = !priceNode.text.isEmpty() ? priceNode.text : priceNode.contentDesc;
            return String.format("App requires payment to install (%s)", price.trim());
        }
        return null;
    }
}
