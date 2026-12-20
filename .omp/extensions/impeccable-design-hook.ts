import type { ExtensionAPI } from "@oh-my-pi/pi-coding-agent";
import { execFile } from "node:child_process";
import { existsSync } from "node:fs";
import { join } from "node:path";

const UI_TOOLS = new Set(["edit", "write", "ast_edit", "multi_edit"]);
const HOOK_SCRIPT = ".opencode/skills/impeccable/scripts/impeccable";

function runDesignHook(cwd: string, payload: Record<string, unknown>): Promise<string> {
	const script = join(cwd, HOOK_SCRIPT);
	if (!existsSync(script)) return Promise.resolve("");
	const { promise, resolve } = Promise.withResolvers<string>();
	const child = execFile(
		script,
		["hook"],
		{ cwd, timeout: 5_000, maxBuffer: 256 * 1024 },
		(_error, stdout) => resolve(String(stdout).trim()),
	);
	try {
		child.stdin?.end(JSON.stringify(payload));
	} catch {
		resolve("");
	}
	return promise;
}

export default function impeccableDesignHook(pi: ExtensionAPI) {
	const pendingInputs = new Map<string, unknown>();

	pi.on("tool_call", async (event) => {
		if (UI_TOOLS.has(event.toolName)) {
			pendingInputs.set(event.toolCallId, event.input);
		}
	});

	pi.on("tool_result", async (event, ctx) => {
		const input = "input" in event ? event.input : pendingInputs.get(event.toolCallId);
		pendingInputs.delete(event.toolCallId);
		if (!UI_TOOLS.has(event.toolName) || event.isError) return;
		const output = await runDesignHook(ctx.cwd, {
			hook_event_name: "PostToolUse",
			tool_name: event.toolName,
			tool_input: input ?? {},
			cwd: ctx.cwd,
		});
		if (output) {
			return { additionalContext: `Impeccable UI check:\n${output}` };
		}
	});

	pi.on("session_shutdown", () => pendingInputs.clear());
}
