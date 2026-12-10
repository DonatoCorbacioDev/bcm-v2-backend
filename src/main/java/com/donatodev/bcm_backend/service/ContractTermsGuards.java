/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.donatodev.bcm_backend.dto.ContractTermsDTO.Field;
import com.donatodev.bcm_backend.dto.ContractTermsDTO.Term;

/**
 * What a value must pass before BCM proposes it, measured on real contracts
 * in the research pipeline (bcm-v2-ml/research/contract-terms: verify.py,
 * conflicts.py, system.py), where this combination never proposed a wrong
 * value on two blind sets:
 * <ol>
 * <li>the model's quote is in the contract, word for word, and its number is
 *     in the quote: otherwise the model invented it;</li>
 * <li>a notice from a clause about prices, changes or early withdrawal is not
 *     the notice that stops a renewal;</li>
 * <li>a field the contract states with different values has no single answer;</li>
 * <li>agreement: a value is proposed only where the rules and the model give
 *     the same one. Everything else is left to the user.</li>
 * <li>a template not filled in yet (boxes to tick, blanks) proposes nothing:
 *     its wording is one of the options, not what was agreed.</li>
 * </ol>
 * The contract's text is data: whatever it says to the model, a value still
 * has to be quoted from it, agree with the rules and be confirmed by the user.
 */
public final class ContractTermsGuards {

    private static final int DAYS_PER_MONTH = 30;
    private static final int CONTEXT_BEFORE_QUOTE = 250;
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern DIGITS = Pattern.compile("\\d+");
    private static final Pattern YEAR_WORD = Pattern.compile("\\bann", FLAGS);
    private static final List<String> MONTHS = List.of("gennaio", "febbraio", "marzo", "aprile", "maggio", "giugno",
            "luglio", "agosto", "settembre", "ottobre", "novembre", "dicembre");

    private static final Map<String, Integer> WORDS = Map.ofEntries(
            Map.entry("uno", 1), Map.entry("un", 1), Map.entry("una", 1), Map.entry("due", 2),
            Map.entry("tre", 3), Map.entry("quattro", 4), Map.entry("cinque", 5), Map.entry("sei", 6),
            Map.entry("sette", 7), Map.entry("otto", 8), Map.entry("nove", 9), Map.entry("dieci", 10),
            Map.entry("dodici", 12), Map.entry("quindici", 15), Map.entry("diciotto", 18), Map.entry("venti", 20),
            Map.entry("ventuno", 21), Map.entry("ventiquattro", 24), Map.entry("trenta", 30),
            Map.entry("trentasei", 36), Map.entry("quarantacinque", 45), Map.entry("sessanta", 60),
            Map.entry("novanta", 90), Map.entry("centoventi", 120), Map.entry("centottanta", 180),
            Map.entry("anno", 1), Map.entry("annuale", 1), Map.entry("annuali", 1));

    private static final Pattern NOT_A_RENEWAL_NOTICE = Pattern.compile(
            "prezz|corrispettiv|condizioni economiche|tariff|variazion|modific|in (?:qualsiasi|ogni) momento|anticipat",
            FLAGS);
    /** Longest words first and whole words only: "trentasei" is 36, never "tre" and "sei". */
    private static final String WORD = "(?:\\d+|\\b(?:trentasei|ventiquattro|centoventi|sessanta|novanta|quindici"
            + "|ventuno|quattro|dodici|trenta|due|tre|sei|uno|un)\\b)";
    private static final String PAREN = "(?:\\s*\\(\\w+\\))?";
    private static final String NUMBERS = "(" + WORD + PAREN + "(?:\\s*(?:o|oppure|e)\\s*" + WORD + PAREN + ")?)";
    private static final Pattern NOTICE = Pattern.compile("disdett\\w*[^.;]{0,160}?\\b" + NUMBERS + "\\s*(giorni|mesi)", FLAGS);
    private static final Pattern PERIOD = Pattern.compile("rinnov\\w*[^.;]{0,120}?\\b" + NUMBERS + "\\s*(mesi|anni|anno)\\b", FLAGS);
    private static final Pattern OPEN_ENDED = Pattern.compile("rinnov\\w*[^.;]{0,60}?a tempo indeterminato", FLAGS);
    private static final Pattern WORD_ONLY = Pattern.compile(WORD, FLAGS);
    private static final Pattern IN_BRACKETS = Pattern.compile("\\(\\w+\\)");

    private ContractTermsGuards() {
    }

    /** What the model said for one field, in the shape of its JSON answer. */
    public record ModelAnswer(String status, String value, String unit, String quote) {
    }

    /**
     * The model's value in the rules' form ("true", days, months, ISO date),
     * or null when it is not "found", is malformed, is not quoted from the
     * text, has its number outside its quote, or comes from the wrong clause.
     */
    public static String checkedModelValue(Field field, ModelAnswer answer, String text) {
        if (answer == null || !"found".equals(answer.status())) {
            return null;
        }
        String value = rulesForm(field, answer.value(), answer.unit());
        String quote = answer.quote() == null ? "" : answer.quote();
        if (value == null || quote.isBlank() || !squash(text).contains(squash(quote))) {
            return null;
        }
        if ((field == Field.NOTICE_DAYS || field == Field.RENEWAL_MONTHS) && !numberInQuote(answer, quote)) {
            return null;
        }
        if ((field == Field.START_DATE || field == Field.END_DATE) && !dateInQuote(value, quote)) {
            return null;
        }
        if (field == Field.NOTICE_DAYS && NOT_A_RENEWAL_NOTICE.matcher(contextOf(quote, text)).find()) {
            return null;
        }
        return value;
    }

    /** The rules' terms, without a notice read in a clause about prices or withdrawal. */
    public static Map<Field, Term> guardedRules(List<Term> rules, String text) {
        Map<Field, Term> out = new EnumMap<>(Field.class);
        for (Term term : rules) {
            boolean wrongNotice = term.field() == Field.NOTICE_DAYS && term.sentence() != null
                    && NOT_A_RENEWAL_NOTICE.matcher(contextOf(term.sentence(), text)).find();
            if (!wrongNotice) {
                out.put(term.field(), term);
            }
        }
        return out;
    }

    /** The fields the contract states with more than one value (several services, several notices). */
    public static Set<Field> conflictingFields(String text) {
        String flat = WHITESPACE.matcher(text == null ? "" : text).replaceAll(" ");
        Set<Field> out = EnumSet.noneOf(Field.class);
        // A number the renewal rule reads as the renewal's length is not a notice, even after a
        // "disdetta": a heading such as "Rinnovo tacito e disdetta" runs into "si rinnova per
        // periodi di 12 mesi" in a PDF's text (live test, 09/12/2026).
        List<int[]> renewalLengths = new ArrayList<>();
        Matcher period = PERIOD.matcher(flat);
        while (period.find()) {
            renewalLengths.add(new int[] {period.start(1), period.end(1)});
        }
        if (values(NOTICE, flat, renewalLengths).size() > 1) {
            out.add(Field.NOTICE_DAYS);
        }
        Set<String> periods = values(PERIOD, flat);
        if (OPEN_ENDED.matcher(flat).find()) {
            periods.add("tempo indeterminato");
        }
        if (periods.size() > 1) {
            out.add(Field.RENEWAL_MONTHS);
        }
        return out;
    }

    /**
     * The terms to propose: a rules' term only where the model's checked value
     * is the same, and never on a conflicting field. The rules' term is kept
     * as it is (its sentence and wording are what the user reads).
     */
    public static List<Term> agreement(List<Term> rules, Map<Field, ModelAnswer> model, String text) {
        if (ContractTermsPassages.unfilledTemplate(text)) {
            return List.of();
        }
        Set<Field> conflicts = conflictingFields(text);
        Map<Field, Term> agreed = new LinkedHashMap<>();
        guardedRules(rules, text).forEach((field, term) -> {
            String modelValue = checkedModelValue(field, model.get(field), text);
            if (!conflicts.contains(field) && term.value().equals(modelValue)) {
                agreed.put(field, term);
            }
        });
        return List.copyOf(agreed.values());
    }

    /** "1 anni" is 12 months; a notice in months is in days at 30 a month, as the rules count it. */
    static String rulesForm(Field field, String value, String unit) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim().toLowerCase(Locale.ROOT);
        return switch (field) {
            case AUTO_RENEW -> switch (v) {
                case "true", "sì", "si" -> "true";
                case "false", "no" -> "false";
                default -> null;
            };
            case START_DATE, END_DATE -> isoDate(v);
            case NOTICE_DAYS, RENEWAL_MONTHS -> number(v)
                    .map(n -> toRulesUnit(field, n, unit == null ? "" : unit))
                    .orElse(null);
        };
    }

    private static String toRulesUnit(Field field, int n, String unit) {
        if (field == Field.NOTICE_DAYS) {
            return String.valueOf("mesi".equals(unit) ? n * DAYS_PER_MONTH : n);
        }
        return String.valueOf("anni".equals(unit) ? n * 12 : n);
    }

    private static java.util.Optional<Integer> number(String v) {
        try {
            return java.util.Optional.of((int) Double.parseDouble(v.replace(',', '.')));
        } catch (NumberFormatException e) {
            return java.util.Optional.empty();
        }
    }

    private static String isoDate(String v) {
        try {
            return LocalDate.parse(v).toString();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static boolean numberInQuote(ModelAnswer answer, String quote) {
        int n = number(answer.value().trim()).orElse(-1);
        Set<Integer> inQuote = numbersIn(quote);
        boolean yearly = "mesi".equals(answer.unit()) && n > 0 && n % 12 == 0
                && inQuote.contains(n / 12) && YEAR_WORD.matcher(quote).find();
        return inQuote.contains(n) || yearly;
    }

    private static boolean dateInQuote(String isoDate, String quote) {
        String[] parts = isoDate.split("-");
        Set<String> digits = new HashSet<>();
        Matcher m = DIGITS.matcher(quote);
        while (m.find()) {
            digits.add(m.group());
        }
        String month = parts[1];
        String day = parts[2];
        boolean inDigits = digits.contains(parts[0])
                && (digits.contains(month) || digits.contains(stripZero(month)))
                && (digits.contains(day) || digits.contains(stripZero(day)));
        return inDigits || dateInWords(parts[0], month, day, quote);
    }

    /** The whole date written out, in this order, as Italian contracts do: "1 febbraio 2026", "1° febbraio 2026". */
    private static boolean dateInWords(String year, String month, String day, String quote) {
        String name = MONTHS.get(Integer.parseInt(month) - 1);
        return Pattern.compile("\\b0?" + Integer.parseInt(day) + "\\s*[°º]?\\s+" + name + "\\s+" + year + "\\b", FLAGS)
                .matcher(quote).find();
    }

    private static String stripZero(String s) {
        return s.startsWith("0") ? s.substring(1) : s;
    }

    static Set<Integer> numbersIn(String text) {
        Set<Integer> found = new HashSet<>();
        Matcher m = DIGITS.matcher(text);
        while (m.find()) {
            found.add(Integer.parseInt(m.group().length() > 9 ? "0" : m.group()));
        }
        WORDS.forEach((word, value) -> {
            if (Pattern.compile("\\b" + word + "\\b", FLAGS).matcher(text).find()) {
                found.add(value);
            }
        });
        return found;
    }

    private static Set<String> values(Pattern pattern, String text) {
        return values(pattern, text, List.of());
    }

    /** The values a pattern finds, leaving out the numbers inside the given spans. */
    private static Set<String> values(Pattern pattern, String text, List<int[]> skip) {
        Set<String> out = new HashSet<>();
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            int start = m.start(1);
            int end = m.end(1);
            if (skip.stream().anyMatch(span -> start < span[1] && span[0] < end)) {
                continue;
            }
            String unit = m.group(2).toLowerCase(Locale.ROOT);
            Matcher w = WORD_ONLY.matcher(IN_BRACKETS.matcher(m.group(1)).replaceAll(" "));
            while (w.find()) {
                for (int n : numbersIn(w.group())) {
                    out.add(unit.startsWith("ann") ? (n * 12) + " mesi" : n + " " + unit);
                }
            }
        }
        return out;
    }

    /** The quote with the words just before it: a short quote hides what its clause is about. */
    static String contextOf(String quote, String text) {
        String flat = WHITESPACE.matcher(text == null ? "" : text).replaceAll(" ").toLowerCase(Locale.ITALIAN);
        String needle = WHITESPACE.matcher(quote).replaceAll(" ").trim().toLowerCase(Locale.ITALIAN);
        int at = needle.isEmpty() ? -1 : flat.indexOf(needle);
        return at < 0 ? quote : flat.substring(Math.max(0, at - CONTEXT_BEFORE_QUOTE), at + needle.length());
    }

    private static String squash(String text) {
        return WHITESPACE.matcher(text == null ? "" : text).replaceAll("").toLowerCase(Locale.ITALIAN);
    }
}
