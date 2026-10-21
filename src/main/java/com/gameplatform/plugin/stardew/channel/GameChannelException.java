package com.gameplatform.plugin.stardew.channel;

/**
 * 与星露谷实例通信失败的分类。
 *
 * <p>分类的意义：运维要能区分「实例没起来」「密钥错了」「网络抖动」，
 * 因为它们对应完全不同的处理方式。吞掉异常或统一返回空数据会让排障变成猜谜。
 */
public class GameChannelException extends RuntimeException {

    public enum Kind {
        /** 实例不可达（容器未运行、网络不通）。 */
        UNREACHABLE,
        /** 鉴权失败（密钥错误或缺失）。 */
        UNAUTHORIZED,
        /** 请求超时。 */
        TIMEOUT,
        /** 上游返回了非预期的响应（结构变化、5xx）。 */
        BAD_RESPONSE
    }

    private final Kind kind;

    public GameChannelException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public GameChannelException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind getKind() {
        return kind;
    }
}
