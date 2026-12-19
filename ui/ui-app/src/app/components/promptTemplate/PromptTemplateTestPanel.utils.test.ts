import { describe, expect, it } from "vitest";
import {
    buildContentKey,
    buildPanelFields,
    buildRenderVariables,
    buildVersionIdentity,
    constraintWarning,
    defaultFieldText,
    fieldKind,
    FieldState,
    omittedFieldHint,
    parseFieldValue,
    renderErrorMessage,
    shouldAcceptRenderResponse,
    TestPanelField
} from "./PromptTemplateTestPanel.utils";
import { VariableSchema } from "./promptTemplateVariables";

const field = (name: string, schema: VariableSchema): TestPanelField => ({
    name,
    source: "both",
    schema,
    kind: fieldKind(schema)
});

describe("fieldKind", () => {
    it("lets a declared enum win over the declared type", () => {
        expect(fieldKind({ type: "integer", enum: [80, 443] })).toBe("enum");
    });

    it("edits objects and arrays as JSON", () => {
        expect(fieldKind({ type: "object" })).toBe("json");
        expect(fieldKind({ type: "array" })).toBe("json");
    });

    it("reads the declared type case-insensitively and falls back to string", () => {
        expect(fieldKind({ type: "Integer" })).toBe("integer");
        expect(fieldKind({ type: "number" })).toBe("number");
        expect(fieldKind({ type: "boolean" })).toBe("boolean");
        expect(fieldKind({ type: "uuid" })).toBe("string");
        expect(fieldKind({})).toBe("string");
    });
});

describe("buildPanelFields", () => {
    it("lists detected names first, then unused declarations, with their kinds", () => {
        const fields = buildPanelFields("Hello {{city}} {{name}}", {
            city: { type: "string", default: "Paris" },
            retries: { type: "integer" }
        });
        expect(fields.map(f => [f.name, f.source, f.kind])).toEqual([
            ["city", "both", "string"],
            ["name", "detected", "string"],
            ["retries", "declared", "integer"]
        ]);
    });

    it("keeps {{#if}} and {{#unless}} subjects available as inputs", () => {
        const fields = buildPanelFields("{{#if urgent}}Escalate.{{/if}}{{#unless premium}}Upgrade.{{/unless}} {{name}}", {
            urgent: { type: "boolean", default: true }
        });
        expect(fields.map(f => [f.name, f.kind])).toEqual([
            ["urgent", "boolean"],
            ["premium", "string"],
            ["name", "string"]
        ]);
    });

    it("supports array-shaped variable declarations", () => {
        expect(buildPanelFields(undefined, [
            { name: "city", type: "string" },
            { name: "enabled", type: "boolean" }
        ]).map(f => [f.name, f.kind])).toEqual([["city", "string"], ["enabled", "boolean"]]);
    });

    it("returns no fields when there is no template and no variables", () => {
        expect(buildPanelFields(undefined, undefined)).toEqual([]);
    });
});

describe("buildRenderVariables", () => {
    const fields = buildPanelFields("{{tone}} {{empty}} {{off}} {{zero}} {{nothing}} {{list}} {{map}}", {
        tone: { type: "string", default: "formal" },
        empty: { type: "string" },
        off: { type: "boolean" },
        zero: { type: "integer" },
        nothing: { type: "object" },
        list: { type: "array" },
        map: { type: "object" }
    });

    it("sends nothing while every input is omitted, so the server applies defaults", () => {
        expect(buildRenderVariables(fields, {})).toEqual({ variables: {}, errors: {} });
    });

    it("sends supplied empty, false, zero, null and empty containers, and leaves omitted inputs out", () => {
        const result = buildRenderVariables(fields, {
            tone: { supplied: false, raw: "casual" },
            empty: { supplied: true, raw: "" },
            off: { supplied: true, raw: "false" },
            zero: { supplied: true, raw: "0" },
            nothing: { supplied: true, raw: "null" },
            list: { supplied: true, raw: "[]" },
            map: { supplied: true, raw: "{}" }
        });
        expect(result).toEqual({
            variables: { empty: "", off: false, zero: 0, nothing: null, list: [], map: {} },
            errors: {}
        });
        expect(result.variables).not.toHaveProperty("tone");
    });

    it("keeps invalid text in an input that is not sent out of both the request and the errors", () => {
        expect(buildRenderVariables(fields, {
            zero: { supplied: false, raw: "1.5" },
            map: { supplied: false, raw: "{\"a\":" }
        })).toEqual({ variables: {}, errors: {} });
    });

    it("leaves invalid supplied inputs out and reports them by name", () => {
        expect(buildRenderVariables(fields, {
            zero: { supplied: true, raw: "1.5" },
            map: { supplied: true, raw: "{\"a\":" },
            empty: { supplied: true, raw: "kept" }
        })).toEqual({
            variables: { empty: "kept" },
            errors: {
                zero: "Enter a whole number, or untick Send.",
                map: "Not valid JSON yet. Fix it, or untick Send."
            }
        });
    });

    it("treats names inherited from Object.prototype as ordinary inputs", () => {
        const protoFields = buildPanelFields("{{constructor}} {{toString}} {{__proto__}}", {
            // A computed key is a real entry; a plain __proto__ key would set the literal's prototype.
            ["__proto__"]: { type: "integer" }
        });
        expect(buildRenderVariables(protoFields, {})).toEqual({ variables: {}, errors: {} });

        const states: Record<string, FieldState> = {
            constructor: { supplied: true, raw: "a" },
            toString: { supplied: true, raw: "b" },
            ["__proto__"]: { supplied: true, raw: "7" }
        };
        expect(JSON.stringify(buildRenderVariables(protoFields, states).variables))
            .toBe("{\"constructor\":\"a\",\"toString\":\"b\",\"__proto__\":7}");

        const invalid = buildRenderVariables(protoFields, { ...states, ["__proto__"]: { supplied: true, raw: "x" } });
        expect(Object.keys(invalid.errors)).toEqual(["__proto__"]);
        expect(invalid.errors["__proto__"]).toBe("Enter a whole number, or untick Send.");
    });
});

describe("parseFieldValue", () => {
    it("keeps string text exactly, including surrounding spaces", () => {
        expect(parseFieldValue(field("s", { type: "string" }), "  hi  ")).toEqual({ value: "  hi  " });
    });

    it("parses whole numbers and rejects partial or fractional ones", () => {
        const integer = field("n", { type: "integer" });
        expect(parseFieldValue(integer, "-12")).toEqual({ value: -12 });
        expect(parseFieldValue(integer, " 7 ")).toEqual({ value: 7 });
        for (const raw of ["", "-", "1.5", "1e3", "9007199254740993"]) {
            expect(parseFieldValue(integer, raw)).toEqual({ error: "Enter a whole number, or untick Send." });
        }
    });

    it("parses numbers and rejects partial ones", () => {
        const number = field("n", { type: "number" });
        expect(parseFieldValue(number, "1e3")).toEqual({ value: 1000 });
        expect(parseFieldValue(number, "-.5")).toEqual({ value: -0.5 });
        expect(parseFieldValue(number, "2.")).toEqual({ value: 2 });
        for (const raw of ["", "-", ".", "1e", "1e+", "Infinity", "1e999", "-1e999", "0x10"]) {
            expect(parseFieldValue(number, raw)).toEqual({ error: "Enter a number, or untick Send." });
        }
    });

    it("reads a sent boolean from its checkbox, so unchecked sends false", () => {
        const flag = field("f", { type: "boolean" });
        expect(parseFieldValue(flag, "true")).toEqual({ value: true });
        expect(parseFieldValue(flag, "false")).toEqual({ value: false });
        expect(parseFieldValue(flag, "")).toEqual({ value: false });
    });

    it("returns the declared enum option itself, keeping its type", () => {
        const choice = field("c", { enum: [1, "1", true] });
        expect(parseFieldValue(choice, "0")).toEqual({ value: 1 });
        expect(parseFieldValue(choice, "1")).toEqual({ value: "1" });
        expect(parseFieldValue(choice, "2")).toEqual({ value: true });
        expect(parseFieldValue(choice, "3")).toEqual({ error: "Choose a value, or untick Send." });
    });

    it("parses JSON, including null, and flags empty or incomplete text", () => {
        const json = field("j", { type: "object" });
        expect(parseFieldValue(json, "null")).toEqual({ value: null });
        expect(parseFieldValue(json, "[1,2]")).toEqual({ value: [1, 2] });
        expect(parseFieldValue(json, " ")).toEqual({ error: "Enter JSON, or untick Send." });
        for (const raw of ["{", "{\"a\"", "{\"a\":", "{\"a\":1"]) {
            expect(parseFieldValue(json, raw)).toEqual({ error: "Not valid JSON yet. Fix it, or untick Send." });
        }
    });

    it("rejects JSON numbers that would be sent as null", () => {
        const json = field("j", { type: "object" });
        for (const raw of ["1e999", "{\"a\": -1e999}", "[1, [2, 1e999]]"]) {
            expect(parseFieldValue(json, raw)).toEqual({ error: "Numbers must be finite. Fix it, or untick Send." });
        }
    });
});

describe("defaultFieldText", () => {
    it("turns a usable default into the text that supplies it", () => {
        expect(defaultFieldText(field("s", { type: "string", default: "formal" }))).toBe("formal");
        expect(defaultFieldText(field("n", { type: "integer", default: 3 }))).toBe("3");
        expect(defaultFieldText(field("x", { type: "number", default: 2.5 }))).toBe("2.5");
        expect(defaultFieldText(field("f", { type: "boolean", default: false }))).toBe("false");
        expect(defaultFieldText(field("c", { enum: ["a", "b"], default: "b" }))).toBe("1");
        expect(defaultFieldText(field("j", { type: "object", default: { a: 1 } }))).toBe("{\n  \"a\": 1\n}");
    });

    it("keeps a string default on an object input a JSON string instead of parsing its contents", () => {
        expect(defaultFieldText(field("j", { type: "object", default: "{}" }))).toBe("\"{}\"");
    });

    it("supplies exactly the declared value, so parsing its text gives the default back", () => {
        const schemas: VariableSchema[] = [
            { type: "string", default: " spaced " },
            { type: "integer", default: -7 },
            { type: "number", default: 1e21 },
            { type: "boolean", default: true },
            { enum: [80, 443], default: 443 },
            { type: "object", default: "{}" },
            { type: "array", default: [1, { a: null }] }
        ];
        schemas.forEach((schema) => {
            const input = field("v", schema);
            expect(parseFieldValue(input, defaultFieldText(input) ?? "")).toEqual({ value: schema.default });
        });
    });

    it("offers no default when there is none, it is null, or the input cannot send it as declared", () => {
        expect(defaultFieldText(field("s", { type: "string" }))).toBeUndefined();
        expect(defaultFieldText(field("j", { type: "object", default: null }))).toBeUndefined();
        expect(defaultFieldText(field("c", { enum: ["a", "b"], default: "z" }))).toBeUndefined();
        expect(defaultFieldText(field("f", { type: "boolean", default: "yes" }))).toBeUndefined();
        expect(defaultFieldText(field("s", { type: "string", default: 5 }))).toBeUndefined();
        expect(defaultFieldText(field("n", { type: "integer", default: "5" }))).toBeUndefined();
        expect(defaultFieldText(field("n", { type: "integer", default: 2.5 }))).toBeUndefined();
        expect(defaultFieldText(field("x", { type: "number", default: "2.5" }))).toBeUndefined();
    });
});

describe("omittedFieldHint", () => {
    it("says what the server does with each omitted input", () => {
        expect(omittedFieldHint({ type: "string" })).toBe("Not sent.");
        expect(omittedFieldHint({ type: "string", default: "formal" }))
            .toBe("Not sent. The server uses the default \"formal\".");
        expect(omittedFieldHint({ type: "string", required: true }))
            .toBe("Not sent. The server will report this required variable as missing.");
        expect(omittedFieldHint({ type: "integer", required: true, default: 3 }))
            .toBe("Not sent. The server uses the default 3, but still reports this required variable as missing.");
    });

    it("treats a null default as no default, like the server", () => {
        expect(omittedFieldHint({ type: "object", default: null })).toBe("Not sent.");
    });
});

describe("constraintWarning", () => {
    const bounded: VariableSchema = { type: "integer", minimum: 1, maximum: 10 };

    it("warns about values outside the declared range", () => {
        expect(constraintWarning(bounded, 0)).toBe("Below the minimum of 1. The server will report it.");
        expect(constraintWarning(bounded, 11)).toBe("Above the maximum of 10. The server will report it.");
    });

    it("stays quiet for values in range and for non-numbers", () => {
        expect(constraintWarning(bounded, 1)).toBeUndefined();
        expect(constraintWarning(bounded, 10)).toBeUndefined();
        expect(constraintWarning(bounded, "0")).toBeUndefined();
    });
});

describe("buildVersionIdentity", () => {
    it("changes when the version changes", () => {
        expect(buildVersionIdentity("default", "greeter", "1"))
            .not.toBe(buildVersionIdentity("default", "greeter", "2"));
    });

    it("changes when the artifact identity changes", () => {
        expect(buildVersionIdentity("default", "greeter", "1"))
            .not.toBe(buildVersionIdentity("other", "greeter", "1"));
    });
});

describe("shouldAcceptRenderResponse", () => {
    it("accepts the response for the latest request on the current version", () => {
        expect(shouldAcceptRenderResponse(3, 3, "g::a::1", "g::a::1")).toBe(true);
    });

    it("rejects a stale response after a newer Render starts", () => {
        expect(shouldAcceptRenderResponse(2, 3, "g::a::1", "g::a::1")).toBe(false);
    });

    it("rejects a stale response after the version identity changes", () => {
        expect(shouldAcceptRenderResponse(3, 3, "g::a::1", "g::a::2")).toBe(false);
    });
});

describe("buildContentKey", () => {
    it("is equal for structurally equal content held in different object references", () => {
        const a = buildContentKey("{{cfg}}", { cfg: { type: "object", default: { a: 1 } } });
        const b = buildContentKey("{{cfg}}", { cfg: { type: "object", default: { a: 1 } } });
        expect(a).toBe(b);
    });

    it("changes when the template text changes", () => {
        expect(buildContentKey("{{a}}", undefined)).not.toBe(buildContentKey("{{b}}", undefined));
    });

    it("changes when a variable default changes", () => {
        const before = buildContentKey("{{cfg}}", { cfg: { type: "object", default: { a: 1 } } });
        const after = buildContentKey("{{cfg}}", { cfg: { type: "object", default: { a: 2 } } });
        expect(before).not.toBe(after);
    });

    it("changes when content arrives after being absent", () => {
        expect(buildContentKey(undefined, undefined)).toBe("[null,null]");
        expect(buildContentKey("{{a}}", undefined)).toBe("[\"{{a}}\",null]");
    });
});

describe("renderErrorMessage", () => {
    it("prefers the ProblemDetails detail", () => {
        expect(renderErrorMessage({
            title: "Bad Request",
            detail: "Variable 'customerName' is required but was not provided."
        })).toBe("Variable 'customerName' is required but was not provided.");
    });

    it("falls back to the ProblemDetails title", () => {
        expect(renderErrorMessage({ title: "Not Found" })).toBe("Not Found");
    });

    it("uses the message of a plain error", () => {
        expect(renderErrorMessage(new Error("Network Error"))).toBe("Network Error");
    });

    it("uses the generic text when nothing is usable", () => {
        expect(renderErrorMessage(undefined)).toBe("Error rendering prompt template");
    });
});
