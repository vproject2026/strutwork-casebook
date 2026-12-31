package dev.casebook;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param node        Node.js 18 or later
 * @param server      the Blackboard MCP server bundle
 * @param storageDir  where the boards live; other agents that use the same directory join the same boards
 * @param evidenceDir where the raw answers of the source systems are kept, so that quotes can be checked against them
 */
@ConfigurationProperties("casebook.blackboard")
public record BlackboardSettings(@DefaultValue("node") String node, Path server, Path storageDir, Path evidenceDir) {

    public BlackboardSettings {
        server = server.toAbsolutePath().normalize();
        storageDir = storageDir.toAbsolutePath().normalize();
        evidenceDir = evidenceDir.toAbsolutePath().normalize();
    }
}
