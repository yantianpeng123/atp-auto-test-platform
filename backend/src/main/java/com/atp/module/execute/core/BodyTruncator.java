package com.atp.module.execute.core;

/**
 * 报文截断工具：调试记录与执行明细落库前统一收口，避免 LONGTEXT 无节制膨胀。
 *
 * <p>只保留首尾片段，中间用 {@code [已截断 N 字符]} 标记，既不丢关键信息（头部通常是结构、
 * 尾部通常是结尾错误），又让单条记录有上界。调试是高频操作，不截断会让调试表体积
 * 比正式报告大一个数量级。
 */
public final class BodyTruncator {

    /** 调试记录默认截断参数：头 4K + 尾 2K 字符 */
    public static final int DEFAULT_HEAD = 4096;
    public static final int DEFAULT_TAIL = 2048;

    private BodyTruncator() {
    }

    public static String truncate(String body) {
        return truncate(body, DEFAULT_HEAD, DEFAULT_TAIL);
    }

    public static String truncate(String body, int headChars, int tailChars) {
        if (body == null || body.isEmpty()) {
            return body;
        }
        int limit = headChars + tailChars;
        if (body.length() <= limit) {
            return body;
        }
        int omitted = body.length() - limit;
        return body.substring(0, headChars)
                + "\n... [已截断 " + omitted + " 字符] ...\n"
                + body.substring(body.length() - tailChars);
    }
}
