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

import static com.google.common.truth.Truth.assertThat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.android.csuite.core.PlayStoreInstaller.PlayStoreInstallerException;
import com.android.csuite.core.PlayStoreInstaller.Rect;
import com.android.csuite.core.PlayStoreInstaller.UiNode;
import com.android.tradefed.device.ITestDevice;
import com.android.tradefed.util.CommandResult;
import com.android.tradefed.util.CommandStatus;
import com.android.tradefed.util.IRunUtil;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;
import org.mockito.Mockito;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@RunWith(JUnit4.class)
public final class PlayStoreInstallerTest {
    private static final String PACKAGE_NAME = "com.example.protectedapp";
    private final ITestDevice mDevice = Mockito.mock(ITestDevice.class);
    private final IRunUtil mRunUtil = Mockito.mock(IRunUtil.class);
    private final DeviceUtils mDeviceUtils = Mockito.mock(DeviceUtils.class);

    private PlayStoreInstaller mInstaller;

    @Before
    public void setUp() {
        mInstaller = new PlayStoreInstaller(mDevice, mRunUtil, mDeviceUtils);
    }

    @Test
    public void parseBounds_validFormat_returnsParsedRect() {
        Rect rect = PlayStoreInstaller.parseBounds("[100,200][300,400]");
        assertNotNull(rect);
        assertThat(rect.left).isEqualTo(100);
        assertThat(rect.top).isEqualTo(200);
        assertThat(rect.right).isEqualTo(300);
        assertThat(rect.bottom).isEqualTo(400);
        assertThat(rect.centerX()).isEqualTo(200);
        assertThat(rect.centerY()).isEqualTo(300);
        assertThat(rect.width()).isEqualTo(200);
        assertThat(rect.height()).isEqualTo(200);
    }

    @Test
    public void parseBounds_invalidOrNullFormat_returnsNull() {
        assertNull(PlayStoreInstaller.parseBounds(null));
        assertNull(PlayStoreInstaller.parseBounds(""));
        assertNull(PlayStoreInstaller.parseBounds("invalid_bounds"));
        assertNull(PlayStoreInstaller.parseBounds("[100,200]"));
    }

    @Test
    public void parseUiHierarchy_validXml_returnsNodes() {
        String xml =
                "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">"
                        + "  <node index=\"0\" text=\"Install\""
                        + " resource-id=\"com.android.vending:id/install_button\""
                        + " class=\"android.widget.Button\" package=\"com.android.vending\""
                        + " content-desc=\"\" clickable=\"true\" enabled=\"true\""
                        + " bounds=\"[100,200][300,250]\" />  <node index=\"1\" text=\"Details\""
                        + " resource-id=\"com.android.vending:id/details\""
                        + " class=\"android.widget.TextView\" package=\"com.android.vending\""
                        + " content-desc=\"\" clickable=\"false\" enabled=\"true\""
                        + " bounds=\"[0,0][500,100]\" /></hierarchy>";

        List<UiNode> nodes = PlayStoreInstaller.parseUiHierarchy(xml);
        assertThat(nodes).hasSize(2);
        assertThat(nodes.get(0).text).isEqualTo("Install");
        assertThat(nodes.get(0).clickable).isTrue();
        assertThat(nodes.get(0).bounds.left).isEqualTo(100);
        assertThat(nodes.get(1).text).isEqualTo("Details");
        assertThat(nodes.get(1).clickable).isFalse();
    }

    @Test
    public void parseUiHierarchy_invalidXml_returnsEmptyList() {
        assertThat(PlayStoreInstaller.parseUiHierarchy(null)).isEmpty();
        assertThat(PlayStoreInstaller.parseUiHierarchy("")).isEmpty();
        assertThat(PlayStoreInstaller.parseUiHierarchy("<malformed><xml>")).isEmpty();
    }

    @Test
    public void findInstallButton_containsInstallText_returnsNode() {
        UiNode node1 =
                new UiNode(
                        "Install",
                        "",
                        "com.android.vending:id/btn",
                        "android.widget.Button",
                        "com.android.vending",
                        true,
                        true,
                        new Rect(100, 200, 300, 250));
        UiNode node2 =
                new UiNode(
                        "Other",
                        "",
                        "com.android.vending:id/txt",
                        "android.widget.TextView",
                        "com.android.vending",
                        false,
                        true,
                        new Rect(0, 0, 100, 50));

        UiNode result = PlayStoreInstaller.findInstallButton(Arrays.asList(node2, node1));
        assertThat(result).isSameInstanceAs(node1);
    }

    @Test
    public void findInstallButton_containsUpdateText_returnsNode() {
        UiNode node =
                new UiNode(
                        "Update",
                        "",
                        "com.android.vending:id/btn",
                        "android.widget.Button",
                        "com.android.vending",
                        true,
                        true,
                        new Rect(100, 200, 300, 250));

        UiNode result = PlayStoreInstaller.findInstallButton(Collections.singletonList(node));
        assertThat(result).isSameInstanceAs(node);
    }

    @Test
    public void findInstallButton_zeroArea_returnsNull() {
        UiNode node =
                new UiNode(
                        "Install",
                        "",
                        "com.android.vending:id/btn",
                        "android.widget.Button",
                        "com.android.vending",
                        true,
                        true,
                        new Rect(100, 200, 100, 200));

        UiNode result = PlayStoreInstaller.findInstallButton(Collections.singletonList(node));
        assertNull(result);
    }

    @Test
    public void hasInstalledButton_openOrPlayText_returnsTrue() {
        UiNode openNode =
                new UiNode(
                        "Open",
                        "",
                        "com.android.vending:id/open",
                        "android.widget.Button",
                        "com.android.vending",
                        true,
                        true,
                        new Rect(100, 200, 300, 250));
        assertTrue(PlayStoreInstaller.hasInstalledButton(Collections.singletonList(openNode)));

        UiNode playNode =
                new UiNode(
                        "Play",
                        "",
                        "com.android.vending:id/play",
                        "android.widget.Button",
                        "com.android.vending",
                        true,
                        true,
                        new Rect(100, 200, 300, 250));
        assertTrue(PlayStoreInstaller.hasInstalledButton(Collections.singletonList(playNode)));

        UiNode installNode =
                new UiNode(
                        "Install",
                        "",
                        "com.android.vending:id/install",
                        "android.widget.Button",
                        "com.android.vending",
                        true,
                        true,
                        new Rect(100, 200, 300, 250));
        assertFalse(PlayStoreInstaller.hasInstalledButton(Collections.singletonList(installNode)));
    }

    @Test
    public void isDownloadingOrInstalling_progressIndicators_returnsTrue() {
        UiNode cancelNode =
                new UiNode(
                        "Cancel",
                        "",
                        "",
                        "android.widget.Button",
                        "com.android.vending",
                        true,
                        true,
                        new Rect(100, 200, 300, 250));
        assertTrue(
                PlayStoreInstaller.isDownloadingOrInstalling(
                        Collections.singletonList(cancelNode)));

        UiNode percentNode =
                new UiNode(
                        "45% of 120 MB",
                        "",
                        "",
                        "android.widget.TextView",
                        "com.android.vending",
                        false,
                        true,
                        new Rect(100, 200, 300, 250));
        assertTrue(
                PlayStoreInstaller.isDownloadingOrInstalling(
                        Collections.singletonList(percentNode)));
    }

    @Test
    public void checkForFatalErrors_errorMessages_returnsErrorMessage() {
        UiNode errorNode =
                new UiNode(
                        "Item not found",
                        "",
                        "",
                        "android.widget.TextView",
                        "com.android.vending",
                        false,
                        true,
                        new Rect(100, 200, 300, 250));
        assertThat(PlayStoreInstaller.checkForFatalErrors(Collections.singletonList(errorNode)))
                .isEqualTo("Item not found");

        UiNode normalNode =
                new UiNode(
                        "Install",
                        "",
                        "",
                        "android.widget.Button",
                        "com.android.vending",
                        true,
                        true,
                        new Rect(100, 200, 300, 250));
        assertNull(PlayStoreInstaller.checkForFatalErrors(Collections.singletonList(normalNode)));
    }

    @Test
    public void install_nullOrEmptyPackage_throwsException() {
        assertThrows(PlayStoreInstallerException.class, () -> mInstaller.install(null));
        assertThrows(PlayStoreInstallerException.class, () -> mInstaller.install(""));
    }

    @Test
    public void install_alreadyInstalledOnDevice_succeedsImmediately() throws Exception {
        Mockito.when(mDeviceUtils.isPackageInstalled(PACKAGE_NAME)).thenReturn(true);
        Mockito.when(mDevice.executeShellV2Command(Mockito.anyString()))
                .thenReturn(createSuccessfulCommandResult(""));

        boolean result = mInstaller.install(PACKAGE_NAME, 10, 1);
        assertTrue(result);
    }

    @Test
    public void isPriceText_priceFormats_returnsTrue() {
        assertTrue(PlayStoreInstaller.isPriceText("$48.99"));
        assertTrue(PlayStoreInstaller.isPriceText("$0.99"));
        assertTrue(PlayStoreInstaller.isPriceText("€48.99"));
        assertTrue(PlayStoreInstaller.isPriceText("48,99 €"));
        assertTrue(PlayStoreInstaller.isPriceText("£48.99"));
        assertTrue(PlayStoreInstaller.isPriceText("¥500"));
        assertTrue(PlayStoreInstaller.isPriceText("₹500"));
        assertTrue(PlayStoreInstaller.isPriceText("US$48.99"));
        assertTrue(PlayStoreInstaller.isPriceText("48.00 kr."));
        assertTrue(PlayStoreInstaller.isPriceText("48,99 zł"));
        assertTrue(PlayStoreInstaller.isPriceText("Buy for $48.99"));
        assertTrue(PlayStoreInstaller.isPriceText("Buy $48.99"));
        assertTrue(PlayStoreInstaller.isPriceText("Buy"));
    }

    @Test
    public void isPriceText_nonPriceFormats_returnsFalse() {
        assertFalse(PlayStoreInstaller.isPriceText("Install"));
        assertFalse(PlayStoreInstaller.isPriceText("Update"));
        assertFalse(PlayStoreInstaller.isPriceText("Open"));
        assertFalse(PlayStoreInstaller.isPriceText("Play"));
        assertFalse(PlayStoreInstaller.isPriceText("In-app purchases"));
        assertFalse(PlayStoreInstaller.isPriceText("Contains ads • In-app purchases"));
        assertFalse(PlayStoreInstaller.isPriceText("45% of 120 MB"));
        assertFalse(PlayStoreInstaller.isPriceText("3.6 ★ 139 reviews"));
        assertFalse(PlayStoreInstaller.isPriceText("50K+ Downloads"));
        assertFalse(PlayStoreInstaller.isPriceText("Item not found"));
        assertFalse(PlayStoreInstaller.isPriceText(null));
        assertFalse(PlayStoreInstaller.isPriceText(""));
    }

    @Test
    public void findInstallButton_priceButtonPresent_returnsNull() {
        UiNode priceNode =
                new UiNode(
                        "$48.99",
                        "",
                        "com.android.vending:id/buy_button",
                        "android.widget.Button",
                        "com.android.vending",
                        true,
                        true,
                        new Rect(100, 200, 300, 250));
        UiNode titleNode =
                new UiNode(
                        "LumaFusion: Pro Video Editing",
                        "",
                        "com.android.vending:id/title",
                        "android.widget.TextView",
                        "com.android.vending",
                        false,
                        true,
                        new Rect(0, 0, 500, 100));

        UiNode result = PlayStoreInstaller.findInstallButton(Arrays.asList(titleNode, priceNode));
        assertNull(result);
    }

    @Test
    public void findPriceButton_priceButtonPresent_returnsNode() {
        UiNode priceNode =
                new UiNode(
                        "$48.99",
                        "",
                        "com.android.vending:id/buy_button",
                        "android.widget.Button",
                        "com.android.vending",
                        true,
                        true,
                        new Rect(100, 200, 300, 250));
        UiNode otherNode =
                new UiNode(
                        "LumaTouch",
                        "",
                        "",
                        "android.widget.TextView",
                        "com.android.vending",
                        false,
                        true,
                        new Rect(0, 0, 100, 50));

        UiNode result = PlayStoreInstaller.findPriceButton(Arrays.asList(otherNode, priceNode));
        assertThat(result).isSameInstanceAs(priceNode);
    }

    @Test
    public void checkForFatalErrors_paidAppPriceButton_returnsPaymentRequiredError() {
        UiNode priceNode =
                new UiNode(
                        "$48.99",
                        "",
                        "com.android.vending:id/buy_button",
                        "android.widget.Button",
                        "com.android.vending",
                        true,
                        true,
                        new Rect(100, 200, 300, 250));

        String error = PlayStoreInstaller.checkForFatalErrors(Collections.singletonList(priceNode));
        assertThat(error).isEqualTo("App requires payment to install ($48.99)");
    }

    @Test
    public void install_fatalErrorDetected_throwsException() throws Exception {
        Mockito.when(mDeviceUtils.isPackageInstalled(PACKAGE_NAME)).thenReturn(false);
        Mockito.when(mDevice.executeShellV2Command(Mockito.anyString()))
                .thenReturn(createSuccessfulCommandResult(""));

        // First dump returns "Item not found"
        String errorXml =
                "<hierarchy><node text=\"Item not found\" bounds=\"[0,0][100,100]\" /></hierarchy>";
        CommandResult dumpResult =
                createSuccessfulCommandResult("UI hierchary dumped to: /data/local/tmp/dump.xml");
        CommandResult catResult = createSuccessfulCommandResult(errorXml);

        Mockito.when(mDevice.executeShellV2Command(Mockito.contains("uiautomator dump")))
                .thenReturn(dumpResult);
        Mockito.when(mDevice.executeShellV2Command(Mockito.contains("cat "))).thenReturn(catResult);

        assertThrows(
                PlayStoreInstallerException.class, () -> mInstaller.install(PACKAGE_NAME, 5, 1));
    }

    @Test
    public void install_paidAppDetected_throwsException() throws Exception {
        Mockito.when(mDeviceUtils.isPackageInstalled(PACKAGE_NAME)).thenReturn(false);
        Mockito.when(mDevice.executeShellV2Command(Mockito.anyString()))
                .thenReturn(createSuccessfulCommandResult(""));

        // UI hierarchy dump for a paid app showing price button "$48.99"
        String paidAppXml =
                "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation=\"0\">"
                        + "  <node index=\"0\" text=\"LumaFusion: Pro Video Editing\""
                        + " class=\"android.widget.TextView\" package=\"com.android.vending\""
                        + " bounds=\"[50,100][400,150]\" />  <node index=\"1\" text=\"$48.99\""
                        + " resource-id=\"com.android.vending:id/buy_button\""
                        + " class=\"android.widget.Button\" package=\"com.android.vending\""
                        + " content-desc=\"\" clickable=\"true\" enabled=\"true\""
                        + " bounds=\"[50,200][350,260]\" />  <node index=\"2\" text=\"In-app"
                        + " purchases\" class=\"android.widget.TextView\""
                        + " package=\"com.android.vending\" bounds=\"[50,270][200,300]\" />"
                        + "</hierarchy>";
        CommandResult dumpResult =
                createSuccessfulCommandResult("UI hierchary dumped to: /data/local/tmp/dump.xml");
        CommandResult catResult = createSuccessfulCommandResult(paidAppXml);

        Mockito.when(mDevice.executeShellV2Command(Mockito.contains("uiautomator dump")))
                .thenReturn(dumpResult);
        Mockito.when(mDevice.executeShellV2Command(Mockito.contains("cat "))).thenReturn(catResult);

        PlayStoreInstallerException exception =
                assertThrows(
                        PlayStoreInstallerException.class,
                        () -> mInstaller.install(PACKAGE_NAME, 5, 1));
        assertThat(exception.getMessage()).contains("App requires payment to install ($48.99)");
    }

    @Test
    public void wakeAndUnlockDevice_sendsWakeupAndDismissKeyguard() throws Exception {
        Mockito.when(mDevice.executeShellV2Command(Mockito.anyString()))
                .thenReturn(createSuccessfulCommandResult(""));

        mInstaller.wakeAndUnlockDevice();

        Mockito.verify(mDevice).executeShellV2Command("input keyevent KEYCODE_WAKEUP");
        Mockito.verify(mDevice).executeShellV2Command("wm dismiss-keyguard");
        Mockito.verify(mDevice, Mockito.never())
                .executeShellV2Command(Mockito.contains("KEYCODE_MENU"));
    }

    private static CommandResult createSuccessfulCommandResult(String stdout) {
        CommandResult commandResult = new CommandResult(CommandStatus.SUCCESS);
        commandResult.setExitCode(0);
        commandResult.setStdout(stdout);
        commandResult.setStderr("");
        return commandResult;
    }
}
