package com.gameplatform.plugin.stardew.controller;

import com.gameplatform.plugin.stardew.channel.GamePlayer;
import com.gameplatform.plugin.stardew.players.StardewPlayerService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 玩家管理接口。
 */
@RestController
@RequestMapping("/api/plugin/stardew/players")
public class StardewPlayerController extends StardewControllerSupport {

    private final StardewPlayerService playerService;

    public StardewPlayerController(StardewPlayerService playerService) {
        this.playerService = playerService;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> list(@RequestParam("instanceId") long instanceId) {
        List<GamePlayer> players = playerService.listPlayers(instanceId);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("players", players);
        body.put("count", players.size());
        return ResponseEntity.ok(body);
    }

    @PostMapping("/kick")
    public ResponseEntity<Map<String, Object>> kick(@RequestParam("instanceId") long instanceId,
                                                    @RequestBody Map<String, Object> request) {
        String playerName = asString(request.get("playerName"));
        boolean alsoBan = Boolean.TRUE.equals(request.get("alsoBan"));
        String reason = asString(request.get("reason"));
        String operator = asString(request.get("operator"));

        playerService.kick(instanceId, playerName, alsoBan, reason, operator);
        return ok("kicked", playerName, alsoBan);
    }

    @PostMapping("/ban")
    public ResponseEntity<Map<String, Object>> ban(@RequestParam("instanceId") long instanceId,
                                                   @RequestBody Map<String, Object> request) {
        String playerName = asString(request.get("playerName"));
        playerService.ban(instanceId, playerName, asString(request.get("reason")), asString(request.get("operator")));
        return ok("banned", playerName, false);
    }

    @PostMapping("/unban")
    public ResponseEntity<Map<String, Object>> unban(@RequestParam("instanceId") long instanceId,
                                                     @RequestBody Map<String, Object> request) {
        String playerName = asString(request.get("playerName"));
        playerService.unban(instanceId, playerName, asString(request.get("operator")));
        return ok("unbanned", playerName, false);
    }

    private static ResponseEntity<Map<String, Object>> ok(String action, String playerName, boolean alsoBan) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("action", action);
        body.put("playerName", playerName);
        if (alsoBan) {
            body.put("alsoBan", true);
        }
        return ResponseEntity.ok(body);
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
