package com.patient.io.common;

import java.util.Comparator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 床号自然序比较器。
 * 解决字符串字典序下 "19床" 排在 "1床" 前面、"10床" 排在 "2床" 前面的问题。
 * 规则：提取床号中的数字块按数值升序；数字前有前缀（如 A1 / ICU-2）先按前缀字母序再按数值；无数字的放后按字典序。
 */
public final class BedNoComparator implements Comparator<String> {

    public static final BedNoComparator INSTANCE = new BedNoComparator();
    private static final Pattern TOKEN_PATTERN = Pattern.compile("^([^\\d]*)(\\d+)(.*)$");

    private BedNoComparator() {
    }

    @Override
    public int compare(String a, String b) {
        if (a == null && b == null) {
            return 0;
        }
        if (a == null) {
            return 1;
        }
        if (b == null) {
            return -1;
        }
        String sa = a.trim();
        String sb = b.trim();
        if (sa.equals(sb)) {
            return 0;
        }

        Matcher ma = TOKEN_PATTERN.matcher(sa);
        Matcher mb = TOKEN_PATTERN.matcher(sb);
        boolean hasNumA = ma.matches();
        boolean hasNumB = mb.matches();

        if (hasNumA && hasNumB) {
            String prefixA = ma.group(1);
            String prefixB = mb.group(1);
            // 纯数字或“数字+床”前缀相同（均为空），直接比较数字
            int prefixCmp = prefixA.compareToIgnoreCase(prefixB);
            if (prefixCmp != 0) {
                // 若一个是纯数字前缀为空、另一个带前缀，纯数字优先排在前面
                if (prefixA.isEmpty()) {
                    return -1;
                }
                if (prefixB.isEmpty()) {
                    return 1;
                }
                return prefixCmp;
            }
            try {
                long numA = Long.parseLong(ma.group(2));
                long numB = Long.parseLong(mb.group(2));
                if (numA != numB) {
                    return Long.compare(numA, numB);
                }
            } catch (NumberFormatException ignored) {
                // 超长数字降级按字符串比较
            }
            return ma.group(3).compareToIgnoreCase(mb.group(3));
        }

        if (hasNumA) {
            return -1;
        }
        if (hasNumB) {
            return 1;
        }
        return sa.compareToIgnoreCase(sb);
    }
}
