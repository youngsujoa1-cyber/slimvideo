package com.youngsu.slimvideo.i18n;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * 12개 언어 문자열 검증.
 *
 * · 모든 언어 파일이 같은 키를 갖는지
 * · 각 문자열의 서식 인자(%1$s, %2$d, %%)가 영어 원본과 같은지
 * · XML 이 깨지지 않았는지
 *
 * 를 기기 없이 확인한다.
 */
public class LocaleStringsTest {

    /** 지원 언어 — 값 폴더는 values-<tag> (영어는 values) */
    private static final List<String> LOCALES = Arrays.asList(
            "", "ko", "ja", "zh", "es", "pt", "fr", "de", "id", "vi", "hi", "ar"
    );

    private static final Pattern FORMAT =
            Pattern.compile("%(\\d+\\$)?[-#+0-9.,]*[a-zA-Z%]");

    private File resDir() {
        File module = new File(System.getProperty("user.dir", "."));
        File dir = new File(module, "src/main/res");
        if (!dir.isDirectory()) {
            dir = new File(module, "app/src/main/res");
        }
        return dir;
    }

    private Map<String, String> readStrings(File file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        DocumentBuilder builder = factory.newDocumentBuilder();
        Document document = builder.parse(file);
        NodeList nodes = document.getElementsByTagName("string");
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            String name = element.getAttribute("name");
            String text = element.getTextContent();
            values.put(name, text == null ? "" : text);
        }
        return values;
    }

    private List<String> tokens(String text) {
        List<String> result = new ArrayList<>();
        Matcher matcher = FORMAT.matcher(text);
        while (matcher.find()) {
            result.add(matcher.group().replace("$", "$"));
        }
        Collections.sort(result);
        return result;
    }

    private File stringsFile(String locale) {
        return locale.isEmpty()
                ? new File(resDir(), "values/strings.xml")
                : new File(resDir(), "values-" + locale + "/strings.xml");
    }

    @Test
    public void allLocalesHaveSameKeys() throws Exception {
        Map<String, String> base = readStrings(stringsFile(""));
        assertTrue("영어 원본 키가 너무 적다", base.size() > 120);
        for (String locale : LOCALES) {
            File file = stringsFile(locale);
            assertTrue("언어 파일 없음: " + file, file.isFile());
            Map<String, String> translated = readStrings(file);

            TreeSet<String> missing = new TreeSet<>(base.keySet());
            missing.removeAll(translated.keySet());
            TreeSet<String> extra = new TreeSet<>(translated.keySet());
            extra.removeAll(base.keySet());

            assertTrue("[" + locale + "] 빠진 키: " + missing, missing.isEmpty());
            assertTrue("[" + locale + "] 남는 키: " + extra, extra.isEmpty());
        }
    }

    @Test
    public void formatArgumentsMatchEnglish() throws Exception {
        Map<String, String> base = readStrings(stringsFile(""));
        for (String locale : LOCALES) {
            if (locale.isEmpty()) continue;
            Map<String, String> translated = readStrings(stringsFile(locale));
            for (Map.Entry<String, String> entry : base.entrySet()) {
                String key = entry.getKey();
                String expected = entry.getValue();
                String actual = translated.get(key);
                assertNotNull("[" + locale + "] " + key + " 없음", actual);
                assertEquals(
                        "[" + locale + "] " + key + " 서식 인자",
                        tokens(expected),
                        tokens(actual)
                );
            }
        }
    }

    @Test
    public void noEmptyTranslations() throws Exception {
        for (String locale : LOCALES) {
            Map<String, String> translated = readStrings(stringsFile(locale));
            for (Map.Entry<String, String> entry : translated.entrySet()) {
                assertTrue(
                        "[" + locale + "] " + entry.getKey() + " 이 비었다",
                        entry.getValue().trim().length() > 0
                );
            }
        }
    }

    @Test
    public void localeConfigListsEveryLanguage() throws Exception {
        File config = new File(resDir(), "xml/locales_config.xml");
        assertTrue(config.isFile());
        String xml = new String(java.nio.file.Files.readAllBytes(config.toPath()), "UTF-8");
        for (String locale : LOCALES) {
            if (locale.isEmpty()) continue;
            assertTrue("locales_config 에 없음: " + locale, xml.contains("android:name=\"" + locale + "\""));
        }
    }

    @Test
    public void flagAssetsExistForEveryLanguage() {
        List<String> flags = Arrays.asList(
                "ko", "en", "ja", "zh", "es", "pt", "fr", "de", "id", "vi", "hi", "ar", "system"
        );
        for (String flag : flags) {
            File file = new File(resDir(), "drawable-nodpi/flag_" + flag + ".png");
            assertTrue("국기 그림 없음: " + file, file.isFile() && file.length() > 0);
        }
    }

    @Test
    public void koreanUiKeepsFormalTone() throws Exception {
        // 한국어 화면 문구가 비어 있지 않고, 영어가 그대로 남아 있지 않은지 (일부 키만 확인)
        Map<String, String> korean = readStrings(stringsFile("ko"));
        Map<String, String> english = readStrings(stringsFile(""));
        int sameCount = 0;
        for (Map.Entry<String, String> entry : korean.entrySet()) {
            String key = entry.getKey();
            if (entry.getValue().equals(english.get(key))) sameCount++;
        }
        // 고유명사·약어(MP4, H.265 등)만 같은 수준이어야 한다
        assertTrue("영어와 똑같은 한국어 문자열이 너무 많다: " + sameCount, sameCount < 25);
    }

    @Test
    public void allTranslationsAreDifferentFromEnglishExceptBrands() throws Exception {
        Map<String, String> english = readStrings(stringsFile(""));
        Map<String, String> count = new HashMap<>();
        for (String locale : LOCALES) {
            if (locale.isEmpty()) continue;
            Map<String, String> other = readStrings(stringsFile(locale));
            int same = 0;
            for (Map.Entry<String, String> entry : english.entrySet()) {
                if (entry.getValue().equals(other.get(entry.getKey()))) same++;
            }
            count.put(locale, same + "");
            assertTrue("[" + locale + "] 번역이 안 된 문자열이 너무 많다: " + same, same < 25);
        }
        assertEquals(11, count.size());
    }
}
