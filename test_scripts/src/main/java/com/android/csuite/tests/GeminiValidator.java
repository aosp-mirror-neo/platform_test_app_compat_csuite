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

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.Scanner;

/** Helper class to evaluate screenshots using Gemini API. */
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
    public static GeminiResult evaluateScreenshot(
            File screenshotFile, String optionApiKey, String optionModel)
            throws IOException, JSONException {
        String apiKey = optionApiKey;
        if (apiKey == null || apiKey.isEmpty()) {
            apiKey = System.getenv("GEMINI_API_KEY");
        }
        if (apiKey == null || apiKey.isEmpty()) {
            throw new IOException("GEMINI_API_KEY is not set via option or environment variable.");
        }

        String model = optionModel;
        if (model == null || model.isEmpty()) {
            model = System.getenv("GEMINI_MODEL");
        }
        if (model == null || model.isEmpty()) {
            model = "gemini-3-flash-preview";
        }

        String requestJson = constructGeminiApiRequest(screenshotFile);
        String url =
                "https://generativelanguage.googleapis.com/v1beta/models/"
                        + model
                        + ":generateContent?key="
                        + apiKey;

        CLog.i("Calling Gemini API model: " + model);
        String responseStr = sendPostRequest(url, requestJson);
        CLog.d("Gemini response: " + responseStr);

        return parseGeminiResponse(responseStr);
    }

    private static String constructGeminiApiRequest(File screenshotFile)
            throws IOException, JSONException {
        byte[] imageBytes = Files.readAllBytes(screenshotFile.toPath());
        String base64Image = Base64.getEncoder().encodeToString(imageBytes);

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

        JSONObject requestJson = new JSONObject();

        JSONArray contentsArray = new JSONArray();
        JSONObject contentObj = new JSONObject();
        contentObj.put("role", "user");

        JSONArray partsArray = new JSONArray();
        JSONObject textPart = new JSONObject();
        textPart.put("text", prompt);
        partsArray.put(textPart);

        JSONObject imagePart = new JSONObject();
        JSONObject inlineData = new JSONObject();
        inlineData.put("mime_type", "image/png");
        inlineData.put("data", base64Image);
        imagePart.put("inline_data", inlineData);
        partsArray.put(imagePart);

        contentObj.put("parts", partsArray);
        contentsArray.put(contentObj);
        requestJson.put("contents", contentsArray);

        JSONObject generationConfig = new JSONObject();
        generationConfig.put("response_mime_type", "application/json");
        requestJson.put("generation_config", generationConfig);

        return requestJson.toString();
    }

    private static String sendPostRequest(String urlStr, String jsonBody) throws IOException {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json; utf-8");
        conn.setRequestProperty("Accept", "application/json");
        conn.setDoOutput(true);
        conn.setConnectTimeout(30000);
        conn.setReadTimeout(60000);

        try (OutputStream os = conn.getOutputStream()) {
            byte[] input = jsonBody.getBytes(StandardCharsets.UTF_8);
            os.write(input, 0, input.length);
        }

        int responseCode = conn.getResponseCode();
        InputStream is =
                (responseCode >= 200 && responseCode < 300)
                        ? conn.getInputStream()
                        : conn.getErrorStream();

        if (is == null) {
            throw new IOException(
                    "HTTP request failed with code " + responseCode + " and no response body.");
        }

        String responseStr;
        try (Scanner scanner = new Scanner(is, StandardCharsets.UTF_8.name())) {
            responseStr = scanner.useDelimiter("\\A").hasNext() ? scanner.next() : "";
        }

        if (responseCode < 200 || responseCode >= 300) {
            CLog.e(
                    "Gemini API HTTP request failed. Code: "
                            + responseCode
                            + ", Response: "
                            + responseStr);
            throw new IOException(
                    "Gemini API call failed with HTTP code " + responseCode + ": " + responseStr);
        }

        return responseStr;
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
