package io.github.joeyzhou.hermes.auth;

import io.github.joeyzhou.hermes.common.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final AuthContextService authContextService;

    public AuthController(AuthService authService, AuthContextService authContextService) {
        this.authService = authService;
        this.authContextService = authContextService;
    }

    @PostMapping("/login")
    public ApiResponse<AuthService.LoginResult> login(@Valid @RequestBody LoginRequest request) {
        return ApiResponse.ok(authService.login(request.username(), request.password()));
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout() {
        authService.logout(authContextService.currentUser());
        return ApiResponse.okMessage("已退出登录");
    }

    @GetMapping("/me")
    public ApiResponse<UserContext> me() {
        return ApiResponse.ok(authContextService.currentUser());
    }

    @GetMapping("/demo-accounts")
    public ApiResponse<List<AuthService.DemoAccountView>> demoAccounts() {
        return ApiResponse.ok(authService.listDemoAccounts());
    }

    public record LoginRequest(
            @NotBlank String username,
            @NotBlank String password
    ) {
    }
}
