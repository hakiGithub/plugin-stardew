package com.gameplatform.plugin.stardew.console;

import com.gameplatform.plugin.service.InstanceFileService;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 日志读取与过滤。
 *
 * <p><b>性能约束：</b>参考实现每次请求都 {@code readFileSync} 整份日志再全量过滤，
 * 前端每 10 秒打一次——大日志会把面板钉死。这里改为只取尾部 N 行，
 * 且过滤在截取之后进行。
 */
@Service
public class StardewLogService {

    /** 单次最多返回的行数，防止把大文件内容塞进响应。 */
    static final int MAX_LINES = 2000;

    /** 允许的日志分类 → 相对工作目录的路径。 */
    static final String SERVER_LOG = "logs/server.log";
    static final String SMAPI_LOG = "logs/SMAPI-latest.txt";

    private final InstanceFileService fileService;

    public StardewLogService(InstanceFileService fileService) {
        this.fileService = fileService;
    }

    /**
     * 读取日志。
     *
     * @param category all / server / error
     * @param lines    请求行数（会被 {@link #MAX_LINES} 限制）
     * @param search   关键字过滤，可空
     */
    public LogResult read(long instanceId, String category, int lines, String search) {
        int bounded = Math.min(Math.max(lines, 1), MAX_LINES);

        String path = switch (category == null ? "all" : category) {
            case "server" -> SERVER_LOG;
            default -> SMAPI_LOG;
        };

        String content;
        try {
            content = fileService.tailText(instanceId, path, bounded, null, StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            // 日志文件不存在（实例还没跑过）不是错误
            return new LogResult(List.of(), path, false, "尚无日志：" + e.getMessage());
        }

        List<String> linesOut = new ArrayList<>();
        for (String line : content.split("\r?\n")) {
            if (line.isEmpty()) {
                continue;
            }
            if (!matchesCategory(line, category)) {
                continue;
            }
            if (search != null && !search.isBlank() && !line.contains(search)) {
                continue;
            }
            linesOut.add(line);
        }
        return new LogResult(linesOut, path, true, null);
    }

    /**
     * 分类过滤。
     *
     * <p>「error」分类用关键词匹配而不是解析日志级别——SMAPI 的日志格式跨版本变过，
     * 关键词更稳。
     */
    static boolean matchesCategory(String line, String category) {
        if (category == null || "all".equals(category)) {
            return true;
        }
        if ("error".equals(category)) {
            return line.contains("ERROR") || line.contains("FATAL") || line.contains("Exception");
        }
        if ("server".equals(category)) {
            return line.contains("[server]") || line.contains("Multiplayer") || line.contains("player");
        }
        return true;
    }

    /**
     * 关键字是否为合法正则；前端传普通文本时不做正则解释，避免 ReDoS。
     */
    static boolean isValidRegex(String candidate) {
        try {
            Pattern.compile(candidate);
            return true;
        } catch (PatternSyntaxException e) {
            return false;
        }
    }

    /**
     * 日志读取结果。
     *
     * @param available 文件是否可读
     * @param message   不可读时的原因
     */
    public record LogResult(List<String> lines, String source, boolean available, String message) {
    }
}
