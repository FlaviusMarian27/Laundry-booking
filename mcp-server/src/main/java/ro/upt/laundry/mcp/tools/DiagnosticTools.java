package ro.upt.laundry.mcp.tools;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.stereotype.Component;

@Component
public class DiagnosticTools {

    @McpTool(
            name = "ping",
            description = "Checks whether the Laundry MCP Server is responding."
    )
    public String ping() {
        return "Laundry MCP Server is operational.";
    }
}
