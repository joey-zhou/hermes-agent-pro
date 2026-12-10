package io.github.joeyzhou.hermes.runtime;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 隔离 Profile 运行所需的环境变量、挂载目录与容器启动命令快照（严格仅含受限 Virtual Key）。
 */
public record ProfileEnvironmentSpec(
        Path profileDir,
        Map<String, String> environment,
        String configYaml,
        List<String> dockerRunCommand
) {
}
