// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Median Browser contributors

package com.xinyv.median;

/**
 * 生成注入脚本时的 JS 双引号字符串字面量编码。
 *
 * <p>注入脚本靠字符串拼接组装，任何未转义的引号或换行都会让整段脚本语法失效，
 * 因此四份注入器（广告标记、密码填充、扫码页、用户脚本）此前各自抄了一份实现。
 * 统一到此处：控制字符一律走反斜杠 u 加四位十六进制，另外补上 BACKSPACE 与
 * FORM FEED 的短转义，输出仍然是合法字面量，只是更短。
 */
final class JsLiteral {
    private JsLiteral() {}

    static String quote(String value) {
        String input = value == null ? "" : value;
        StringBuilder out = new StringBuilder(input.length() + 2).append('"');
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '"' || c == '\\') out.append('\\').append(c);
            else if (c == '\b') out.append("\\b");
            else if (c == '\f') out.append("\\f");
            else if (c == '\n') out.append("\\n");
            else if (c == '\r') out.append("\\r");
            else if (c == '\t') out.append("\\t");
            else if (c < 0x20 || c == '\u2028' || c == '\u2029') {
                String hex = Integer.toHexString(c);
                out.append("\\u");
                for (int pad = hex.length(); pad < 4; pad++) out.append('0');
                out.append(hex);
            } else out.append(c);
        }
        return out.append('"').toString();
    }
}
