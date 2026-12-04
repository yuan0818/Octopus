-- 模型上下文窗口（输入 + 输出），与 max_tokens 输出上限分开。
-- 老记录 NULL 使用 256000 tokens；可按真实模型容量调整为 512000、1000000 或自定义。
-- JPA ddl-auto=update 的本地环境会自动加列；其他环境在部署前执行一次。
ALTER TABLE agent_model ADD COLUMN context_window_tokens INT NULL AFTER max_tokens;
