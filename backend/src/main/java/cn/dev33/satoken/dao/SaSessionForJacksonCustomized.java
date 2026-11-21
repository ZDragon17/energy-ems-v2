package cn.dev33.satoken.dao;

import cn.dev33.satoken.session.SaSession;

/**
 * Sa-Token 1.39 把这个完整类名写入 Redis 会话 JSON。保留类名供滚动升级和回退读取。
 */
public class SaSessionForJacksonCustomized extends SaSession {

    private static final long serialVersionUID = 1L;

    public SaSessionForJacksonCustomized() {
    }

    public SaSessionForJacksonCustomized(String id) {
        super(id);
    }
}
