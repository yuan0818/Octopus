package io.yuan.octopus.scenario.extension;

import io.yuan.octopus.verification.VerificationTools;
import java.util.*;

/** Business verification tools are discoverable beside functions but never run during a PURE trial. */
final class VerificationCatalog {
    private VerificationCatalog() {}
    static FunctionCatalog.Entry entry(VerificationTools.Tool tool) {
        var e=new FunctionCatalog.Entry();
        e.id=tool.id();e.version=VerificationTools.VERSION;e.kind="VERIFICATION";e.title=tool.title();
        e.summary=tool.description();e.category="verification";e.determinism="OBSERVATION";
        e.stages=List.of(VerificationTools.STAGE);e.tags=List.of("数据校验","数据库","缓存","一致性","SQL","Redis","JMeter");
        e.whenToUse="需要验证接口结果或业务副作用；完整返回体优先使用 verify.response@1。";
        e.whenNotToUse="生成阶段连接数据库查询业务行、从当前响应推导预期、把存在性检查当完整一致性。";
        e.description="SQL 生成前读取目标环境 DDL，独立构造查询；使用请求身份定位，禁止复制被测查询。类型与时间语义依据契约，不进行字符串/数字、空值/缺失或时区的猜测转换。凭据由执行环境解析。SQL/Redis 默认单轮读取；仅明确等待异步同步时配置 retry={maxAttempts:含首次总轮数2–100,intervalMillis:100–5000,reason:具体异步依据}，间隔小于 timeoutMillis（1000–30000）。只重读存储，匹配即停止；Kafka 不设置 retry。";
        var p=new ExtensionModel.Param();p.name="plan";p.type="OBJECT";p.description="结构化验证计划；verify.response 使用 reads、expected、arrays、times、timeoutMillis；可添加 nullEquivalences:[{path:具体字段路径,reason:契约或序列化依据}]，仅明确允许的字段缺失与 null 等价，默认 [] 严格区分；不豁免非空值、数组记录或身份字段，不因校验失败自动添加。其余使用 kind、connection、description、sql/redis/kafka、expect、timeoutMillis。SQL/Redis 可显式添加 retry，省略或 null 时只读一轮。与现有数据断言格式相同。";
        e.params=List.of(p);
        var output=new ExtensionModel.Output();output.type="OBJECT";output.description="NOT_EXECUTED 与已校验的 check（kind/path/expectedJson）；真实运行返回 PASS、FAIL 或 ERROR 及逐字段差异、查询证据。";
        e.outputs=Map.of("check",output);
        e.usage="调用 prepare_verification，arguments={name:\""+e.key()+"\",arguments:{plan:验证计划}}，将返回 check 加上 id 放入 HTTP 调用 checks；编译为 JMeter 扩展执行。不要放入请求预处理，也不要调用 try_function 查询存储。";
        return e;
    }
}
