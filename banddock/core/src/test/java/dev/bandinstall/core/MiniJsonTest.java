package dev.bandinstall.core;

import dev.bandinstall.core.util.MiniJson;

/** RED 阶段：MiniJson 尚为桩实现，这些断言应全部失败。 */
public final class MiniJsonTest {
    public static void main(String[] args) {
        TestKit.begin("MiniJson.object");
        MiniJson.Object o = MiniJson.parseObject(
                "{\"package\":\"com.x.demo\",\"name\":\"演示\",\"config\":{\"designWidth\":106}}");
        TestKit.eq(o.getString("package"), "com.x.demo", "getString package");
        TestKit.eq(o.getString("name"), "演示", "getString 中文值");
        TestKit.eq(o.getObject("config").getInt("designWidth"), 106, "嵌套 getInt");

        TestKit.begin("MiniJson.numbers");
        MiniJson.Object n = MiniJson.parseObject(
                "{\"versionCode\":12,\"neg\":-3,\"ver\":\"1.0.0\",\"minPlatformVersion\":1070000}");
        TestKit.eq(n.getInt("versionCode"), 12, "正整数");
        TestKit.eq(n.getInt("neg"), -3, "负整数");
        TestKit.eq(n.getString("ver"), "1.0.0", "版本号字符串");

        TestKit.begin("MiniJson.escapes");
        MiniJson.Object e = MiniJson.parseObject(
                "{\"a\":\"line\\nbreak\",\"b\":\"quote\\\"inside\",\"c\":\"back\\\\slash\",\"d\":\"tab\\there\"}");
        TestKit.eq(e.getString("a"), "line\nbreak", "\\n 转义");
        TestKit.eq(e.getString("b"), "quote\"inside", "\\\" 转义");
        TestKit.eq(e.getString("c"), "back\\slash", "\\\\ 转义");
        TestKit.eq(e.getString("d"), "tab\there", "\\t 转义");

        TestKit.begin("MiniJson.unicode");
        MiniJson.Object u = MiniJson.parseObject("{\"t\":\"\\u624b\\u73af\"}");
        TestKit.eq(u.getString("t"), "手环", "\\uXXXX 解码");

        TestKit.begin("MiniJson.whitespace");
        MiniJson.Object w = MiniJson.parseObject(
                "  {  \"package\" :  \"p\" ,\n\t\"versionCode\" : 7 }  ");
        TestKit.eq(w.getString("package"), "p", "键值间空白");
        TestKit.eq(w.getInt("versionCode"), 7, "跨行空白");

        TestKit.begin("MiniJson.errors");
        TestKit.throws_(MiniJson.JsonException.class,
                () -> MiniJson.parseObject("{\"a\":}"), "值缺失应报错");
        TestKit.throws_(MiniJson.JsonException.class,
                () -> MiniJson.parseObject("{\"a\":\"unterminated}"), "字符串未闭合应报错");
        TestKit.throws_(MiniJson.JsonException.class,
                () -> MiniJson.parseObject("{\"a\":1"), "对象未闭合应报错");
        TestKit.throws_(MiniJson.JsonException.class,
                () -> MiniJson.parseObject("[1,2]"), "非对象根应报错");
        TestKit.throws_(MiniJson.JsonException.class,
                () -> MiniJson.parseObject(""), "空输入应报错");

        TestKit.begin("MiniJson.missing");
        MiniJson.Object m = MiniJson.parseObject("{\"a\":1}");
        TestKit.eq(m.getString("nope"), null, "缺失键返回 null");
        TestKit.eq(m.getIntOr("nope", -1), -1, "getIntOr 默认值");

        System.exit(TestKit.summary("MiniJsonTest"));
    }
}
