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

package com.android.csuite.tests;

import com.android.tradefed.log.LogUtil.CLog;
import com.android.tradefed.util.CommandResult;
import com.android.tradefed.util.CommandStatus;
import com.android.tradefed.util.RunUtil;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/** Helper class to evaluate screenshots using Gemini via Stubby. */
public final class GeminiValidator {

    public static class GeminiResult {
        public final String status;
        public final String reason;

        public GeminiResult(String status, String reason) {
            this.status = status;
            this.reason = reason;
        }
    }

    /**
     * Evaluates a screenshot using Gemini.
     *
     * @param screenshotFile The screenshot file to evaluate.
     * @return The Gemini evaluation result.
     * @throws IOException If file operations fail.
     * @throws JSONException If JSON parsing fails.
     */
    public static GeminiResult evaluateScreenshot(File screenshotFile)
            throws IOException, JSONException {
        File requestFile = null;
        File responseFile = null;
        String requestContent = constructStubbyRequest(screenshotFile);
        requestFile = File.createTempFile("gemini_request_", ".textproto");
        Files.write(requestFile.toPath(), requestContent.getBytes());

        responseFile = File.createTempFile("gemini_response_", ".json");

        try {
            String target = "blade:google.ai.generativelanguage.v1main.generativeservice-prod";
            String method = "google.ai.generativelanguage.v1main.GenerativeService.GenerateContent";

            String[] cmd = {
                "stubby",
                "call",
                "--output_json",
                "--infile=" + requestFile.getAbsolutePath(),
                "--outfile=" + responseFile.getAbsolutePath(),
                target,
                method
            };

            CLog.i("Running stubby command: " + String.join(" ", cmd));
            CommandResult runResult = RunUtil.getDefault().runTimedCmd(60000, cmd);

            if (runResult.getStatus() != CommandStatus.SUCCESS) {
                String stderr = runResult.getStderr();
                CLog.e("Stubby failed. Stderr: " + stderr);
                throw new IOException("Stubby call failed: " + stderr);
            }

            String responseStr = new String(Files.readAllBytes(responseFile.toPath()));
            CLog.d("Stubby response: " + responseStr);

            return parseGeminiResponse(responseStr);

        } finally {
            if (requestFile != null) {
                requestFile.delete();
            }
            if (responseFile != null) {
                responseFile.delete();
            }
        }
    }

    private static String constructStubbyRequest(File screenshotFile) throws IOException {
        byte[] imageBytes = Files.readAllBytes(screenshotFile.toPath());
        String octalBytes = toOctalString(imageBytes);

        String prompt =
                "Evaluate this screenshot of an app for rendering or layout issues.\n"
                    + "Look for:\n"
                    + "1. Letterboxing (large black bars on top/bottom or left/right).\n"
                    + "2. Black edges or borders around the app content.\n"
                    + "3. Incorrect font or colors representation (e.g., unreadable text,"
                    + " overlapping text, weird color blocks).\n"
                    + "\n"
                    + "Disregard any feedback related to \"Google Play Store\" window or screen"
                    + " background.\n"
                    + "4. Detect any app's error messages or error popup dialogs.\n"
                    + "5. In games or highly graphical apps, make sure to distinguish between thin"
                    + " intended letterboxing (especially angled or diagonal) and actual apps"
                    + " rendering issue.\n"
                    + "\n"
                    + " 6. Letterboxing areas are pure black color and do not contain any content."
                    + " In case the app uses black color as its background and fills the whole"
                    + " screen or when color is dark but not black, it is not considered an"
                    + " issue.\n"
                    + "\n"
                    + "7. App has to show a visible window otherwise it should be reported as an"
                    + " error. If the only visible app is Google Play, it should be reported as an"
                    + " error. \n"
                    + "\n"
                    + "8. Pop up messages about account creation or set up are not considered"
                    + " errors.\n"
                    + "\n"
                    + " Respond ONLY with a JSON object in the following format:\n"
                    + "{\n"
                    + "  \"status\": \"OK\" or \"ERROR\",\n"
                    + "  \"reason\": \"detailed description of the issues, or empty if OK\"\n"
                    + "}";

        String escapedPrompt = prompt.replace("\"", "\\\"");

        StringBuilder sb = new StringBuilder();
        sb.append("model: \"models/gemini-3-flash-preview\"\n");
        sb.append("contents {\n");
        sb.append("  role: \"USER\"\n");
        sb.append("  parts {\n");
        sb.append("    text: \"").append(escapedPrompt.replace("\n", "\\n")).append("\"\n");
        sb.append("  }\n");
        sb.append("  parts {\n");
        sb.append("    inline_data {\n");
        sb.append("      mime_type: \"image/png\"\n");
        sb.append("      data: \"").append(octalBytes).append("\"\n");
        sb.append("    }\n");
        sb.append("  }\n");
        sb.append("}\n");
        sb.append("generation_config {\n");
        sb.append("  response_mime_type: \"application/json\"\n");
        sb.append("}\n");

        return sb.toString();
    }

    private static String toOctalString(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 4);
        for (byte b : bytes) {
            sb.append(String.format("\\%03o", b & 0xFF));
        }
        return sb.toString();
    }

    private static GeminiResult parseGeminiResponse(String responseStr) throws JSONException {
        JSONObject responseJson = new JSONObject(responseStr);
        if (!responseJson.has("candidates")
                || responseJson.getJSONArray("candidates").length() == 0) {
            return new GeminiResult(
                    "ERROR", "Gemini returned no candidates. Response: " + responseStr);
        }

        JSONObject candidate = responseJson.getJSONArray("candidates").getJSONObject(0);
        if (!candidate.has("content")
                || !candidate.getJSONObject("content").has("parts")
                || candidate.getJSONObject("content").getJSONArray("parts").length() == 0) {
            return new GeminiResult(
                    "ERROR", "Gemini returned empty content. Response: " + responseStr);
        }

        String textResult =
                candidate
                        .getJSONObject("content")
                        .getJSONArray("parts")
                        .getJSONObject(0)
                        .getString("text");
        CLog.d("Gemini text result: " + textResult);

        String cleanedText = textResult.trim();
        if (cleanedText.startsWith("```json")) {
            cleanedText = cleanedText.substring(7);
        }
        if (cleanedText.startsWith("```")) {
            cleanedText = cleanedText.substring(3);
        }
        if (cleanedText.endsWith("```")) {
            cleanedText = cleanedText.substring(0, cleanedText.length() - 3);
        }
        cleanedText = cleanedText.trim();

        try {
            JSONObject resultJson = new JSONObject(cleanedText);
            return new GeminiResult(
                    resultJson.getString("status"), resultJson.optString("reason", ""));
        } catch (JSONException e) {
            return new GeminiResult(
                    "ERROR",
                    "Failed to parse Gemini text result as JSON: "
                            + e.getMessage()
                            + ". Text: "
                            + textResult);
        }
    }

    private GeminiValidator() {}
}
