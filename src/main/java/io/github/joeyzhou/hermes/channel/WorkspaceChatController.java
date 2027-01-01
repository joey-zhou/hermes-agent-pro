package io.github.joeyzhou.hermes.channel;

import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/workspace")
public class WorkspaceChatController {

    private final AuthContextService authContextService;
    private final WorkspaceChatService workspaceChatService;

    public WorkspaceChatController(
            AuthContextService authContextService,
            WorkspaceChatService workspaceChatService
    ) {
        this.authContextService = authContextService;
        this.workspaceChatService = workspaceChatService;
    }

    @PostMapping("/chat")
    public ApiResponse<WorkspaceChatService.WorkspaceChatResponse> chat(@Valid @RequestBody ChatPayload payload) {
        UserContext caller = authContextService.currentUser();
        return ApiResponse.ok(workspaceChatService.chat(
                caller,
                new WorkspaceChatService.WorkspaceChatRequest(
                        payload.profileId(), payload.sessionId(), payload.model(), payload.message(),
                        payload.taskContext(), payload.sensitivityLevel(), payload.targetMemoryZone()
                )
        ));
    }

    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamChat(@Valid @RequestBody ChatPayload payload) {
        UserContext caller = authContextService.currentUser();
        return workspaceChatService.streamChat(
                caller,
                new WorkspaceChatService.WorkspaceChatRequest(
                        payload.profileId(), payload.sessionId(), payload.model(), payload.message(),
                        payload.taskContext(), payload.sensitivityLevel(), payload.targetMemoryZone()
                )
        );
    }

    public record ChatPayload(
            Long profileId,
            String sessionId,
            String model,
            @NotBlank String message,
            String taskContext,
            String sensitivityLevel,
            String targetMemoryZone
    ) {
    }
}
