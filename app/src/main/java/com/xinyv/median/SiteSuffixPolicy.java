// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

/**
 * 站点键（eTLD+1 的近似）提取。
 *
 * <p>拦截规则的「同站」豁免和侧滑手势的导航链判定必须用同一套后缀表，否则同一次跳转
 * 在两边会得出不同结论。此前两个类各存了一份逐字节相同的表与算法，这里合成一份。
 * 不追求完整的公共后缀列表，只覆盖最常见的二级后缀与独立租户型托管域名。
 */
final class SiteSuffixPolicy {
    private SiteSuffixPolicy() {}

    private static final String TWO_LEVEL_SUFFIXES =
            "|ac.uk|co.uk|gov.uk|org.uk|me.uk|com.cn|net.cn|org.cn|gov.cn|com.tw|net.tw|org.tw|" +
            "com.au|net.au|org.au|edu.au|co.jp|ne.jp|or.jp|co.kr|or.kr|co.nz|org.nz|co.in|firm.in|" +
            "com.br|com.mx|com.sg|com.hk|com.my|com.ph|com.tr|com.ar|com.pl|com.ua|co.za|co.il|" +
            "github.io|appspot.com|blogspot.com|wordpress.com|pages.dev|workers.dev|vercel.app|netlify.app|" +
            "herokuapp.com|firebaseapp.com|web.app|azurewebsites.net|cloudfront.net|notion.site|duckdns.org|";

    /** 输入需已归一化：小写、无尾点。主机名不足两段时原样返回。 */
    static String siteKey(String host) {
        String value = host == null ? "" : host;
        int lastDot = value.lastIndexOf('.');
        if (lastDot <= 0 || lastDot == value.length() - 1) return value;
        int secondDot = value.lastIndexOf('.', lastDot - 1);
        if (secondDot < 0) return value;
        String suffix = value.substring(secondDot + 1);
        if (TWO_LEVEL_SUFFIXES.contains("|" + suffix + "|")) {
            int thirdDot = value.lastIndexOf('.', secondDot - 1);
            return value.substring(thirdDot + 1);
        }
        return suffix;
    }
}
