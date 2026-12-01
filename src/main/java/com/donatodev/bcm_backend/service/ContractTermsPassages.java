/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The pieces of a contract the language model reads: the windows with the
 * most words about duration, renewal and notice. A whole contract is slow on
 * a small model and dilutes the clause that matters; sentences are not used
 * because PDF text breaks them on abbreviations ("racc. A/R").
 * <p>
 * Same selection as the research pipeline it was measured with
 * (bcm-v2-ml/research/contract-terms/pipeline/passages.py).
 */
public final class ContractTermsPassages {

    static final int LIMIT = 6;
    static final int WINDOW = 700;
    static final int STEP = 350;
    private static final Pattern STRONG = Pattern.compile("tacit|rinnov|disdett|proroga|indeterminat",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern WEAK = Pattern.compile("durata|scadenz|preavviso|recess|decorr",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private ContractTermsPassages() {
    }

    private record Window(int start, int score) {
    }

    /** The best windows of the text, in reading order, overlapping ones merged. */
    public static List<String> select(String text) {
        String flat = WHITESPACE.matcher(text == null ? "" : text).replaceAll(" ");
        List<Window> scored = new ArrayList<>();
        for (int start = 0; start < Math.max(1, flat.length() - STEP); start += STEP) {
            String chunk = flat.substring(start, Math.min(flat.length(), start + WINDOW));
            int score = 2 * count(STRONG, chunk) + count(WEAK, chunk);
            if (score > 0) {
                scored.add(new Window(start, score));
            }
        }
        List<Window> best = scored.stream()
                .sorted(Comparator.comparingInt(Window::score).reversed())
                .limit(LIMIT)
                .sorted(Comparator.comparingInt(Window::start))
                .toList();
        List<int[]> spans = new ArrayList<>();
        for (Window window : best) {
            int end = Math.min(flat.length(), window.start() + WINDOW);
            int[] last = spans.isEmpty() ? null : spans.get(spans.size() - 1);
            if (last != null && last[1] >= window.start()) {
                last[1] = Math.max(last[1], end);
            } else {
                spans.add(new int[] {window.start(), end});
            }
        }
        return spans.stream().map(span -> flat.substring(span[0], span[1])).toList();
    }

    static final int MAX_CLAUSES = 8;
    private static final Pattern CLAUSE_WORDS = Pattern.compile("tacit|rinnov|disdett|proroga|preavviso|indeterminat",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SENTENCE = Pattern.compile("[^.;!?]+[.;!?]?");

    /**
     * The sentences about renewal and notice, short enough to read, in reading
     * order: what the user checks against the PDF whatever the model said.
     */
    public static List<String> clauses(String text) {
        String flat = WHITESPACE.matcher(text == null ? "" : text).replaceAll(" ");
        List<String> out = new ArrayList<>();
        Matcher m = SENTENCE.matcher(flat);
        while (m.find() && out.size() < MAX_CLAUSES) {
            String sentence = m.group().trim();
            if (sentence.length() >= 40 && sentence.length() <= 400 && CLAUSE_WORDS.matcher(sentence).find()
                    && !out.contains(sentence)) {
                out.add(sentence);
            }
        }
        return out;
    }

    private static int count(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }
}
