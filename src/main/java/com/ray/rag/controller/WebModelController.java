package com.ray.rag.controller;

import com.ray.rag.exception.BizException;
import com.ray.rag.security.UserContext;
import com.ray.rag.service.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/web/v1")
public class WebModelController {
    private final ModelProfiles profiles;
    private final PermissionService permissions;
    private final ChatSessionService sessions;
    private final StreamingRagService pipeline;
    private final VisionService vision;

    public record Models(String active,boolean can_switch,List<ModelProfiles.View> profiles) {}
    public record Selection(String profile) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void reject(String k,Object v) { throw BizException.badRequest("仅支持预设配置"); }
    }

    @GetMapping("/models")
    public Models models() {
        return new Models(profiles.active(),UserContext.isAdmin(),
                List.of(profiles.view("cloud"),profiles.view("local")));
    }

    @PutMapping("/models")
    public Models select(@RequestBody Selection request) {
        if (!UserContext.isAdmin()) throw BizException.forbidden("需要系统管理员权限");
        profiles.select(request.profile());
        return models();
    }

    public record ImageRequest(WebController.Request chat, String image_base64,String profile) {
        @com.fasterxml.jackson.annotation.JsonAnySetter
        public void reject(String k,Object v) { throw BizException.badRequest("无效的提问字段"); }
    }
    public record ImageAnswer(WebController.Answer result,String observation,String advice) {}

    @PostMapping("/chat/image")
    public ImageAnswer image(@RequestBody ImageRequest body) {
        if (body.chat()==null) throw BizException.badRequest("需要提问参数");
        var dto = body.chat().dto();
        var scope = permissions.authorizeQuery(dto.getQuestion(),dto.getKbIds());
        var image = vision.decode(body.image_base64());
        var sid = sessions.getOrCreateSession(dto.getSessionId(),scope);
        var response = pipeline.image(dto.getQuestion(),scope,sid,image,vision,body.profile(),dto.getMode());
        return new ImageAnswer(WebController.Answer.from(response.result()),
                response.analysis().observation(),response.analysis().advice());
    }
}
