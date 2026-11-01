package com.nitro.swiftkeywhisper.config;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class PromptBudgetTest {
    private static int bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    @Test
    public void shortContextIsJoinedUnchanged() {
        assertEquals("a b c", PromptBudget.fit("", Arrays.asList("a", "b", "c"), 800));
    }

    @Test
    public void basePromptComesFirst() {
        assertEquals("Teknik metin. a b", PromptBudget.fit("Teknik metin.", Arrays.asList("a", "b"), 800));
    }

    @Test
    public void overBudgetKeepsNewestWordsOnly() {
        List<String> words = new ArrayList<>();
        for (int i = 0; i < 400; i++) words.add("kelime" + i);
        String out = PromptBudget.fit("", words, 200);
        assertTrue(bytes(out) <= 200);
        assertTrue("en yeni kelime korunmalı", out.endsWith("kelime399"));
        assertFalse("en eski kelime atılmalı", out.contains("kelime0 "));
        // sıra korunur: kelime398 kelime399'dan önce
        assertTrue(out.indexOf("kelime398") < out.indexOf("kelime399"));
    }

    @Test
    public void budgetIsMeasuredInUtf8BytesNotChars() {
        // 'ğ' 2 bayt: karakter sayısı 896 altı olsa da bayt sınırı aşılmamalı
        List<String> words = new ArrayList<>();
        for (int i = 0; i < 300; i++) words.add("çığşöü" + (i % 10));
        String out = PromptBudget.fit("", words, 800);
        assertTrue("bayt: " + bytes(out), bytes(out) <= 800);
        assertTrue(out.length() < bytes(out));
    }

    @Test
    public void baseIsKeptAndContextShrinksAroundIt() {
        String base = "Mühendislik terimleri: akışkanlar mekaniği, termodinamik.";
        List<String> words = new ArrayList<>();
        for (int i = 0; i < 300; i++) words.add("söz" + i);
        String out = PromptBudget.fit(base, words, 300);
        assertTrue(out.startsWith(base));
        assertTrue(bytes(out) <= 300);
        assertTrue(out.endsWith("söz299"));
    }

    @Test
    public void oversizedBaseIsTruncatedOnWordBoundaryWithinBudget() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) sb.append("uzunkelime ");
        String out = PromptBudget.fit(sb.toString(), Arrays.asList("x"), 100);
        assertTrue(bytes(out) <= 100);
        assertFalse(out.isEmpty());
    }

    @Test
    public void failingFieldCaseStaysUnderGroqLimit() {
        // Sahada 993 karaktere çıkıp HTTP 400 veren 150 kelimelik Türkçe bağlam.
        String sample = "Şimdi annemden İzmir Şehir Hastanesi'nde yapılan boğazına yapılan biyopsi için sanırım "
                + "patoloji raporlarını istemiş Burada başka bir doktora görüncek Gidip şehir hastanesinden "
                + "bunun raporunu al falan demiş ama sanıyorum buna gerek yok demiş En azından bütün raporları "
                + "bulabiliriz diye düşünüyorum Şimdi kontrol amaçlı önce bütün bu hastanede yapılan işte raporlar "
                + "doktorların verdiği yazılar falan kontrolleri şehir hastanesindekiler diğerleri falan hepsini";
        List<String> words = new ArrayList<>(Arrays.asList(sample.split("\\s+")));
        while (words.size() < 150) words.addAll(Arrays.asList(sample.split("\\s+")));
        words = words.subList(0, 150);
        String out = PromptBudget.fit("", words, PromptBudget.MAX_PROMPT_BYTES);
        assertTrue(bytes(out) <= PromptBudget.MAX_PROMPT_BYTES);
        assertTrue("Groq limiti 896", PromptBudget.MAX_PROMPT_BYTES < 896);
    }

    @Test
    public void emptyAndNullInputsAreSafe() {
        assertEquals("", PromptBudget.fit(null, null, 800));
        assertEquals("", PromptBudget.fit("", new ArrayList<String>(), 800));
        assertEquals("base", PromptBudget.fit("base", new ArrayList<String>(), 800));
    }
}
