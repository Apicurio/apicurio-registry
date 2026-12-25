// @vitest-environment jsdom
import "@testing-library/jest-dom/vitest";
import { afterEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { PromptTemplateTestPanel } from "./PromptTemplateTestPanel";

const renderPromptTemplate = vi.fn();
vi.mock("@services/useGroupsService.ts", () => ({
    useGroupsService: () => ({ renderPromptTemplate })
}));

const panel = (variables: Record<string, any>, template: string) => (
    <PromptTemplateTestPanel
        groupId="g"
        artifactId="a"
        version="1"
        template={template}
        variables={variables}
    />
);

const renderButton = () => screen.getByRole("button", { name: "Render" });
const sendBox = (name: string) => screen.getByRole("checkbox", { name: `Send ${name}` });

const renderAndExpectPayload = async (payload: Record<string, unknown>): Promise<void> => {
    fireEvent.click(renderButton());
    expect(await screen.findByText("rendered text")).toBeInTheDocument();
    expect(renderPromptTemplate).toHaveBeenLastCalledWith("g", "a", "1", payload);
};

afterEach(() => {
    cleanup();
    renderPromptTemplate.mockReset();
});

describe("PromptTemplateTestPanel input presence", () => {
    it("names the stored version it renders and explains Send", () => {
        render(panel({ name: { type: "string" } }, "{{name}}"));

        expect(screen.getByText(
            "Renders the stored version 1. Unsaved draft edits are not included. " +
            "Only inputs marked Send are sent; the server applies defaults to the rest."
        )).toBeInTheDocument();
    });

    it("starts every input not sent, says what the server will do, and sends nothing", async () => {
        renderPromptTemplate.mockResolvedValue({ rendered: "rendered text" });
        render(panel({ tone: { type: "string", required: true, default: "formal" } }, "{{tone}}"));

        expect(sendBox("tone")).not.toBeChecked();
        expect(screen.getByLabelText("tone")).toHaveValue("");
        expect(screen.getByLabelText("tone")).toHaveAttribute("placeholder", "Not sent");
        expect(screen.getByText(
            "Not sent. The server uses the default \"formal\", but still reports this required variable as missing."
        )).toBeInTheDocument();

        await renderAndExpectPayload({});
    });

    it("supplies the default with Use default, and keeps the text when Send is unticked", async () => {
        renderPromptTemplate.mockResolvedValue({ rendered: "rendered text" });
        render(panel({ tone: { type: "string", default: "formal" } }, "{{tone}}"));

        fireEvent.click(screen.getByRole("button", { name: "Use default for tone" }));
        expect(screen.getByLabelText("tone")).toHaveValue("formal");
        expect(sendBox("tone")).toBeChecked();
        await renderAndExpectPayload({ tone: "formal" });

        fireEvent.click(sendBox("tone"));
        expect(screen.getByLabelText("tone")).toHaveValue("formal");
        expect(screen.getByText("Not sent. The server uses the default \"formal\".")).toBeInTheDocument();
        await renderAndExpectPayload({});
    });

    it("pretty-prints an object default supplied with Use default", () => {
        render(panel({ items: { type: "array", default: [1, 2] } }, "{{items}}"));

        fireEvent.click(screen.getByRole("button", { name: "Use default for items" }));

        expect(screen.getByLabelText("items")).toHaveValue("[\n  1,\n  2\n]");
    });

    it("ticks Send when the user types, and keeps a cleared input as an explicit empty string", async () => {
        renderPromptTemplate.mockResolvedValue({ rendered: "rendered text" });
        render(panel({ note: { type: "string" } }, "{{note}}"));

        fireEvent.change(screen.getByLabelText("note"), { target: { value: "x" } });
        expect(sendBox("note")).toBeChecked();
        fireEvent.change(screen.getByLabelText("note"), { target: { value: "" } });

        expect(screen.getByText("Sends an empty string.")).toBeInTheDocument();
        await renderAndExpectPayload({ note: "" });
    });

    it("sends false for a boolean that is sent but unchecked, true once checked, and nothing once unticked", async () => {
        renderPromptTemplate.mockResolvedValue({ rendered: "rendered text" });
        render(panel({ urgent: { type: "boolean" } }, "{{#if urgent}}Now.{{/if}}"));

        fireEvent.click(sendBox("urgent"));
        expect(screen.getByText("Sends false.")).toBeInTheDocument();
        await renderAndExpectPayload({ urgent: false });

        fireEvent.click(screen.getByRole("checkbox", { name: "urgent" }));
        await renderAndExpectPayload({ urgent: true });

        fireEvent.click(sendBox("urgent"));
        await renderAndExpectPayload({});
    });

    it("sends the chosen enum option with its declared type", async () => {
        renderPromptTemplate.mockResolvedValue({ rendered: "rendered text" });
        render(panel({ port: { type: "integer", enum: [80, 443] } }, "{{port}}"));

        fireEvent.change(screen.getByLabelText("port"), { target: { value: "1" } });

        expect(sendBox("port")).toBeChecked();
        await renderAndExpectPayload({ port: 443 });
    });

    it("blocks Render while a sent number does not parse, and keeps the text once Send is unticked", async () => {
        renderPromptTemplate.mockResolvedValue({ rendered: "rendered text" });
        render(panel({ count: { type: "integer" } }, "{{count}}"));
        const input = screen.getByLabelText("count");

        fireEvent.change(input, { target: { value: "-" } });
        expect(input).toHaveValue("-");
        expect(screen.getByText("Enter a whole number, or untick Send.")).toBeInTheDocument();
        expect(renderButton()).toBeDisabled();

        fireEvent.click(sendBox("count"));
        expect(input).toHaveValue("-");
        expect(screen.getByText("This text is not valid yet. It is kept, but not sent.")).toBeInTheDocument();
        expect(renderButton()).toBeEnabled();
        await renderAndExpectPayload({});
    });

    it("sends a value outside the declared range, warning locally that the server will report it", async () => {
        renderPromptTemplate.mockResolvedValue({ rendered: "rendered text" });
        render(panel({ count: { type: "integer", minimum: 0 } }, "{{count}}"));

        fireEvent.change(screen.getByLabelText("count"), { target: { value: "-5" } });

        expect(screen.getByText("Below the minimum of 0. The server will report it.")).toBeInTheDocument();
        expect(renderButton()).toBeEnabled();
        await renderAndExpectPayload({ count: -5 });
    });

    it("keeps JSON exactly as typed at every keystroke and flags it until it parses", () => {
        render(panel({ cfg: { type: "object" } }, "{{cfg}}"));
        const textarea = screen.getByLabelText("cfg");

        const typed = "{\"a\":1}";
        for (let i = 1; i < typed.length; i++) {
            fireEvent.change(textarea, { target: { value: typed.slice(0, i) } });
            expect(textarea).toHaveValue(typed.slice(0, i));
            expect(screen.getByText("Not valid JSON yet. Fix it, or untick Send.")).toBeInTheDocument();
        }
        fireEvent.change(textarea, { target: { value: typed } });
        expect(screen.queryByText("Not valid JSON yet. Fix it, or untick Send.")).not.toBeInTheDocument();
    });

    it("handles variable names inherited from Object.prototype like any other input", async () => {
        renderPromptTemplate.mockResolvedValue({ rendered: "rendered text" });
        render(panel({}, "{{constructor}} {{toString}} {{__proto__}}"));

        for (const name of ["constructor", "toString", "__proto__"]) {
            expect(sendBox(name)).not.toBeChecked();
            expect(screen.getByLabelText(name)).toHaveValue("");
            expect(screen.getByLabelText(name)).toHaveAttribute("aria-invalid", "false");
        }
        expect(renderButton()).toBeEnabled();

        fireEvent.change(screen.getByLabelText("constructor"), { target: { value: "a" } });
        fireEvent.change(screen.getByLabelText("toString"), { target: { value: "b" } });
        fireEvent.change(screen.getByLabelText("__proto__"), { target: { value: "c" } });
        fireEvent.click(renderButton());

        expect(await screen.findByText("rendered text")).toBeInTheDocument();
        expect(JSON.stringify(renderPromptTemplate.mock.lastCall?.[3]))
            .toBe("{\"constructor\":\"a\",\"toString\":\"b\",\"__proto__\":\"c\"}");
    });

    it("sends a string default on an object input as a string with Use default", async () => {
        renderPromptTemplate.mockResolvedValue({ rendered: "rendered text" });
        render(panel({ cfg: { type: "object", default: "{}" } }, "{{cfg}}"));

        fireEvent.click(screen.getByRole("button", { name: "Use default for cfg" }));

        expect(screen.getByLabelText("cfg")).toHaveValue("\"{}\"");
        await renderAndExpectPayload({ cfg: "{}" });
    });

    it("sends a typed JSON null as null", async () => {
        renderPromptTemplate.mockResolvedValue({ rendered: "rendered text" });
        render(panel({ cfg: { type: "object" } }, "{{cfg}}"));

        fireEvent.change(screen.getByLabelText("cfg"), { target: { value: "null" } });

        expect(screen.getByText("Sends null.")).toBeInTheDocument();
        await renderAndExpectPayload({ cfg: null });
    });
});

describe("PromptTemplateTestPanel results", () => {
    it("shows a successful empty output", async () => {
        renderPromptTemplate.mockResolvedValue({ rendered: "" });
        render(panel({ name: { type: "string" } }, "{{name}}"));

        fireEvent.click(renderButton());

        expect(await screen.findByText("Rendered successfully. The output is empty.")).toBeInTheDocument();
    });

    it("shows server validation errors next to the variable and in the summary", async () => {
        renderPromptTemplate.mockResolvedValue({
            rendered: "Write in a formal tone.",
            validationErrors: [{ variableName: "tone", message: "Required variable is missing" }]
        });
        render(panel({ tone: { type: "string", required: true, default: "formal" } }, "Write in a {{tone}} tone."));

        fireEvent.click(renderButton());

        expect(await screen.findByText("Server: Required variable is missing")).toBeInTheDocument();
        expect(screen.getByText("Validation Errors")).toBeInTheDocument();
        expect(screen.getByText("Write in a formal tone.")).toBeInTheDocument();
    });

    it("marks the output stale after an input changes", async () => {
        renderPromptTemplate.mockResolvedValue({ rendered: "rendered text" });
        render(panel({ name: { type: "string" } }, "{{name}}"));
        await renderAndExpectPayload({});

        fireEvent.change(screen.getByLabelText("name"), { target: { value: "Ada" } });

        expect(screen.getByText("Inputs changed after this result. Render again to update it.")).toBeInTheDocument();
        expect(screen.getByText("rendered text")).toBeInTheDocument();
    });
});
