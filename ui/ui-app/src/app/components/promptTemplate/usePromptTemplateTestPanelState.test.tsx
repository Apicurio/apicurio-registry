// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from "vitest";
import { act, cleanup, renderHook } from "@testing-library/react";
import { RenderPromptResponse } from "@models/RenderPromptResponse.ts";
import { VariableSchema } from "./promptTemplateVariables";
import {
    UsePromptTemplateTestPanelStateArgs,
    usePromptTemplateTestPanelState
} from "./usePromptTemplateTestPanelState";

type Variables = Record<string, VariableSchema> | undefined;

type Deferred = {
    promise: Promise<RenderPromptResponse>;
    resolve: (v: RenderPromptResponse) => void;
};

const deferred = (): Deferred => {
    let resolve!: (v: RenderPromptResponse) => void;
    const promise = new Promise<RenderPromptResponse>((res) => {
        resolve = res;
    });
    return { promise, resolve };
};

const V1_TEMPLATE = "{{cfg}}";
const v1Variables = (): Variables => ({ cfg: { type: "object", default: { a: 1 } } });
const V2_TEMPLATE = "{{items}}";
const v2Variables = (): Variables => ({ items: { type: "array", default: [1, 2] } });
const MIXED_TEMPLATE = "{{tone}} {{note}} {{off}} {{count}}";
const mixedVariables = (): Variables => ({
    tone: { type: "string", required: true, default: "formal" },
    note: { type: "string" },
    off: { type: "boolean" },
    count: { type: "integer" }
});

const args = (
    version: string,
    template: string | undefined,
    variables: Variables,
    renderPromptTemplate: UsePromptTemplateTestPanelStateArgs["groups"]["renderPromptTemplate"] = vi.fn()
): UsePromptTemplateTestPanelStateArgs => ({
    groupId: "g",
    artifactId: "a",
    version,
    template,
    variables,
    groups: { renderPromptTemplate }
});

const renderPanelState = (initial: UsePromptTemplateTestPanelStateArgs) => renderHook(
    (props: UsePromptTemplateTestPanelStateArgs) => usePromptTemplateTestPanelState(props),
    { initialProps: initial }
);

afterEach(() => {
    cleanup();
});

describe("usePromptTemplateTestPanelState", () => {
    it("starts with every input omitted, so Render sends no variables and leaves defaults to the server", async () => {
        const renderPromptTemplate = vi.fn().mockResolvedValue({ rendered: "out" });
        const { result } = renderPanelState(args("1", MIXED_TEMPLATE, mixedVariables(), renderPromptTemplate));

        expect(result.current.fields.map(f => f.name)).toEqual(["tone", "note", "off", "count"]);
        expect(result.current.states).toEqual({});
        await act(async () => result.current.doRender());

        expect(renderPromptTemplate).toHaveBeenCalledWith("g", "a", "1", {});
    });

    it("sends exactly the supplied values, including an empty string, false and zero", async () => {
        const renderPromptTemplate = vi.fn().mockResolvedValue({ rendered: "out" });
        const { result } = renderPanelState(args("1", MIXED_TEMPLATE, mixedVariables(), renderPromptTemplate));

        act(() => {
            result.current.setFieldText("note", "");
            result.current.setFieldText("off", "false");
            result.current.setFieldText("count", "0");
        });
        await act(async () => result.current.doRender());

        expect(renderPromptTemplate).toHaveBeenCalledWith("g", "a", "1", { note: "", off: false, count: 0 });
    });

    it("supplies the declared default on request and stops sending it once Send is unticked", async () => {
        const renderPromptTemplate = vi.fn().mockResolvedValue({ rendered: "out" });
        const { result } = renderPanelState(args("1", MIXED_TEMPLATE, mixedVariables(), renderPromptTemplate));

        act(() => result.current.applyDefault("tone"));
        expect(result.current.states.tone).toEqual({ supplied: true, raw: "formal" });
        await act(async () => result.current.doRender());
        expect(renderPromptTemplate).toHaveBeenLastCalledWith("g", "a", "1", { tone: "formal" });

        act(() => result.current.setSupplied("tone", false));
        expect(result.current.states.tone).toEqual({ supplied: false, raw: "formal" });
        await act(async () => result.current.doRender());
        expect(renderPromptTemplate).toHaveBeenLastCalledWith("g", "a", "1", {});
    });

    it("keeps invalid text when Send is unticked, without sending it or blocking Render", async () => {
        const renderPromptTemplate = vi.fn().mockResolvedValue({ rendered: "out" });
        const { result } = renderPanelState(args("1", MIXED_TEMPLATE, mixedVariables(), renderPromptTemplate));

        act(() => result.current.setFieldText("count", "1.5"));
        expect(result.current.inputErrors).toEqual({ count: "Enter a whole number, or untick Send." });

        act(() => result.current.setSupplied("count", false));
        expect(result.current.states.count).toEqual({ supplied: false, raw: "1.5" });
        expect(result.current.inputErrors).toEqual({});
        await act(async () => result.current.doRender());
        expect(renderPromptTemplate).toHaveBeenLastCalledWith("g", "a", "1", {});

        // Ticking Send again brings the kept text back, and with it the error.
        act(() => result.current.setSupplied("count", true));
        expect(result.current.inputErrors).toEqual({ count: "Enter a whole number, or untick Send." });
    });

    it("sends false for a boolean whose Send box is ticked while its checkbox is not", async () => {
        const renderPromptTemplate = vi.fn().mockResolvedValue({ rendered: "out" });
        const { result } = renderPanelState(args("1", MIXED_TEMPLATE, mixedVariables(), renderPromptTemplate));

        act(() => result.current.setSupplied("off", true));
        await act(async () => result.current.doRender());

        expect(renderPromptTemplate).toHaveBeenLastCalledWith("g", "a", "1", { off: false });
    });

    it("keeps raw text verbatim and blocks Render while a supplied input does not parse", async () => {
        const renderPromptTemplate = vi.fn().mockResolvedValue({ rendered: "out" });
        const { result } = renderPanelState(args("1", V1_TEMPLATE, v1Variables(), renderPromptTemplate));

        act(() => result.current.setFieldText("cfg", "{\"a\":"));
        expect(result.current.states.cfg).toEqual({ supplied: true, raw: "{\"a\":" });
        expect(result.current.inputErrors).toEqual({ cfg: "Not valid JSON yet. Fix it, or untick Send." });
        act(() => result.current.doRender());
        expect(renderPromptTemplate).not.toHaveBeenCalled();

        act(() => result.current.setFieldText("cfg", "{\"a\":5}"));
        expect(result.current.inputErrors).toEqual({});
        await act(async () => result.current.doRender());
        expect(renderPromptTemplate).toHaveBeenCalledWith("g", "a", "1", { cfg: { a: 5 } });
    });

    it("resets inputs once content arrives after mount", () => {
        const { result, rerender } = renderPanelState(args("1", undefined, undefined));
        expect(result.current.fields).toEqual([]);

        rerender(args("1", V1_TEMPLATE, v1Variables()));

        expect(result.current.fields.map(f => f.name)).toEqual(["cfg"]);
        expect(result.current.states).toEqual({});
    });

    it("resets inputs when the new version's content arrives after the version switch", () => {
        const { result, rerender } = renderPanelState(args("1", V1_TEMPLATE, v1Variables()));
        act(() => result.current.setFieldText("cfg", "{\"b\":2}"));

        // The version page keeps showing the previous content until the new content loads.
        rerender(args("2", V1_TEMPLATE, v1Variables()));
        rerender(args("2", V2_TEMPLATE, v2Variables()));

        expect(result.current.fields.map(f => f.name)).toEqual(["items"]);
        expect(result.current.states).toEqual({});
    });

    it("keeps user input when the parent passes equal content in new object references", () => {
        const { result, rerender } = renderPanelState(args("1", V1_TEMPLATE, v1Variables()));

        act(() => result.current.setFieldText("cfg", "{\"b\":2}"));
        rerender(args("1", V1_TEMPLATE, v1Variables()));

        expect(result.current.states.cfg).toEqual({ supplied: true, raw: "{\"b\":2}" });
    });

    it("reports a successful empty output as an empty string, not as no result", async () => {
        const renderPromptTemplate = vi.fn().mockResolvedValue({ rendered: "" });
        const { result } = renderPanelState(args("1", V1_TEMPLATE, v1Variables(), renderPromptTemplate));
        expect(result.current.renderedOutput).toBeUndefined();

        await act(async () => result.current.doRender());

        expect(result.current.renderedOutput).toBe("");
        expect(result.current.isLoading).toBe(false);
    });

    it("keeps server validation errors and request errors apart", async () => {
        const renderPromptTemplate = vi.fn()
            .mockResolvedValueOnce({
                rendered: "Write in a formal tone.",
                validationErrors: [{ variableName: "tone", message: "Required variable is missing" }]
            })
            .mockRejectedValueOnce({ title: "Not Found", detail: "No version '1' found." });
        const { result } = renderPanelState(args("1", MIXED_TEMPLATE, mixedVariables(), renderPromptTemplate));

        await act(async () => result.current.doRender());
        expect(result.current.renderedOutput).toBe("Write in a formal tone.");
        expect(result.current.validationErrors).toEqual([{ variableName: "tone", message: "Required variable is missing" }]);
        expect(result.current.error).toBe("");

        await act(async () => result.current.doRender());
        expect(result.current.error).toBe("No version '1' found.");
        expect(result.current.validationErrors).toEqual([]);
        expect(result.current.renderedOutput).toBeUndefined();
    });

    it("marks the result stale when an input changes, until the next Render", async () => {
        const renderPromptTemplate = vi.fn().mockResolvedValue({ rendered: "out" });
        const { result } = renderPanelState(args("1", MIXED_TEMPLATE, mixedVariables(), renderPromptTemplate));

        await act(async () => result.current.doRender());
        expect(result.current.isStale).toBe(false);

        act(() => result.current.setFieldText("note", "hi"));
        expect(result.current.isStale).toBe(true);
        expect(result.current.renderedOutput).toBe("out");

        await act(async () => result.current.doRender());
        expect(result.current.isStale).toBe(false);

        // Changing only what is sent also changes the request, so it marks the result stale too.
        act(() => result.current.setSupplied("note", false));
        expect(result.current.isStale).toBe(true);
    });

    it("marks a result stale as soon as it arrives when inputs changed while it was loading", async () => {
        const pending = deferred();
        const renderPromptTemplate = vi.fn().mockReturnValue(pending.promise);
        const { result } = renderPanelState(args("1", MIXED_TEMPLATE, mixedVariables(), renderPromptTemplate));

        act(() => result.current.doRender());
        act(() => result.current.setFieldText("note", "changed"));
        await act(async () => pending.resolve({ rendered: "for the old inputs" }));

        expect(result.current.renderedOutput).toBe("for the old inputs");
        expect(result.current.isStale).toBe(true);
    });

    it("ignores an older Render response that resolves after a newer Render started", async () => {
        const first = deferred();
        const second = deferred();
        const renderPromptTemplate = vi.fn().mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise);
        const { result } = renderPanelState(args("1", V1_TEMPLATE, v1Variables(), renderPromptTemplate));

        act(() => result.current.doRender());
        act(() => result.current.doRender());
        await act(async () => second.resolve({ rendered: "newer" }));
        await act(async () => first.resolve({ rendered: "older" }));

        expect(result.current.renderedOutput).toBe("newer");
        expect(result.current.isLoading).toBe(false);
    });

    it("ignores a Render response that resolves after the new version's content arrived", async () => {
        const pending = deferred();
        const renderPromptTemplate = vi.fn().mockReturnValue(pending.promise);
        const { result, rerender } = renderPanelState(args("1", V1_TEMPLATE, v1Variables(), renderPromptTemplate));

        act(() => result.current.doRender());
        expect(result.current.isLoading).toBe(true);

        rerender(args("2", V2_TEMPLATE, v2Variables(), renderPromptTemplate));
        await act(async () => pending.resolve({ rendered: "stale" }));

        expect(result.current.renderedOutput).toBeUndefined();
        expect(result.current.isLoading).toBe(false);
    });
});
