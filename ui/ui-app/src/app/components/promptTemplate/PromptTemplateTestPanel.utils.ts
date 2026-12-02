import {
    extractTemplateVariableNames,
    reconcileTemplateVariables,
    ReconciledVariable,
    VariableSchema
} from "./promptTemplateVariables";

export type PromptVariableLike = VariableSchema;

export const toDeclaredMap = (
    variables: Record<string, VariableSchema> | VariableSchema[] | undefined
): Record<string, VariableSchema> | undefined => {
    if (!variables) {
        return undefined;
    }
    if (Array.isArray(variables)) {
        const map: Record<string, VariableSchema> = {};
        for (const variable of variables) {
            if (variable.name) {
                map[variable.name] = variable;
            }
        }
        return map;
    }
    return variables;
};

export const defaultSchemaForDetected = (): VariableSchema => ({
    type: "string",
    required: false
});

export const schemaForField = (entry: ReconciledVariable): VariableSchema => {
    return entry.schema ?? defaultSchemaForDetected();
};

/** How a Test Prompt input is edited and parsed. Enums win over the declared type. */
export type FieldKind = "string" | "integer" | "number" | "boolean" | "enum" | "json";

export const fieldKind = (schema: VariableSchema): FieldKind => {
    if (schema.enum && schema.enum.length > 0) {
        return "enum";
    }
    switch ((schema.type || "string").toLowerCase()) {
        case "integer":
            return "integer";
        case "number":
            return "number";
        case "boolean":
            return "boolean";
        case "object":
        case "array":
            return "json";
        default:
            return "string";
    }
};

export type TestPanelField = {
    name: string;
    source: ReconciledVariable["source"];
    schema: VariableSchema;
    kind: FieldKind;
};

/** The Test Prompt inputs for a template: detected names first, then unused declarations. */
export const buildPanelFields = (
    template: string | undefined,
    variables: Record<string, VariableSchema> | VariableSchema[] | undefined
): TestPanelField[] => {
    return reconcileTemplateVariables(extractTemplateVariableNames(template || ""), toDeclaredMap(variables))
        .map((entry) => {
            const schema = schemaForField(entry);
            return { name: entry.name, source: entry.source, schema, kind: fieldKind(schema) };
        });
};

/**
 * One Test Prompt input. Only supplied inputs (Send ticked) are sent, so the server applies
 * defaults and required checks to the rest. The raw text is kept exactly as typed, also while
 * the input is not sent, and parsed on demand; booleans store "true"/"false" and enums the
 * index of the chosen option.
 */
export type FieldState = {
    supplied: boolean;
    raw: string;
};

/** Inputs start omitted: defaults are left to the server, not pre-filled. */
export const OMITTED_FIELD: FieldState = { supplied: false, raw: "" };

/**
 * The entry for a variable name in a map keyed by name. Only own entries count: names such as
 * "constructor" or "toString" are valid variables and must not resolve to Object.prototype members.
 */
export const ownEntry = <T>(map: Record<string, T>, name: string): T | undefined => {
    return Object.prototype.hasOwnProperty.call(map, name) ? map[name] : undefined;
};

/** The state of an input. Inputs without their own entry are omitted. */
export const fieldStateOf = (states: Record<string, FieldState>, name: string): FieldState => {
    return ownEntry(states, name) ?? OMITTED_FIELD;
};

const INTEGER_TEXT = /^[+-]?\d+$/;
const NUMBER_TEXT = /^[+-]?(\d+(\.\d*)?|\.\d+)([eE][+-]?\d+)?$/;

/** JSON.stringify would send Infinity (e.g. from 1e999) as null. */
const hasNonFiniteNumber = (value: unknown): boolean => {
    if (typeof value === "number") {
        return !Number.isFinite(value);
    }
    if (value !== null && typeof value === "object") {
        return Object.values(value).some(hasNonFiniteNumber);
    }
    return false;
};

export type ParsedField = { value: unknown } | { error: string };

/** Parse the raw text of an input without changing it. Partial input yields an error. */
export const parseFieldValue = (field: TestPanelField, raw: string): ParsedField => {
    const text = raw.trim();
    switch (field.kind) {
        case "string":
            return { value: raw };
        case "integer":
            if (!INTEGER_TEXT.test(text) || !Number.isSafeInteger(Number(text))) {
                return { error: "Enter a whole number, or untick Send." };
            }
            return { value: Number(text) };
        case "number":
            if (!NUMBER_TEXT.test(text) || !Number.isFinite(Number(text))) {
                return { error: "Enter a number, or untick Send." };
            }
            return { value: Number(text) };
        case "boolean":
            // A sent boolean is its checkbox: unchecked sends false.
            return { value: raw === "true" };
        case "enum": {
            const options = field.schema.enum ?? [];
            const index = Number(raw);
            if (raw === "" || !Number.isInteger(index) || index < 0 || index >= options.length) {
                return { error: "Choose a value, or untick Send." };
            }
            return { value: options[index] };
        }
        case "json": {
            if (text === "") {
                return { error: "Enter JSON, or untick Send." };
            }
            let value: unknown;
            try {
                value = JSON.parse(text);
            } catch {
                return { error: "Not valid JSON yet. Fix it, or untick Send." };
            }
            if (hasNonFiniteNumber(value)) {
                return { error: "Numbers must be finite. Fix it, or untick Send." };
            }
            return { value };
        }
    }
};

export type RenderVariables = {
    /** The request body's variables: supplied, valid inputs only. */
    variables: Record<string, unknown>;
    /** Parse errors of supplied inputs, by name. Render is blocked while any exist. */
    errors: Record<string, string>;
};

export const buildRenderVariables = (
    fields: TestPanelField[],
    states: Record<string, FieldState>
): RenderVariables => {
    // Collected as entries: assigning a "__proto__" key would set the prototype instead of a value.
    const variables: [string, unknown][] = [];
    const errors: [string, string][] = [];
    fields.forEach((field) => {
        const state = fieldStateOf(states, field.name);
        if (!state.supplied) {
            return;
        }
        const parsed = parseFieldValue(field, state.raw);
        if ("error" in parsed) {
            errors.push([field.name, parsed.error]);
        } else {
            variables.push([field.name, parsed.value]);
        }
    });
    return { variables: Object.fromEntries(variables), errors: Object.fromEntries(errors) };
};

/** The server treats a null default as no default. */
const hasUsableDefault = (schema: VariableSchema): boolean => {
    return schema.default !== undefined && schema.default !== null;
};

/**
 * Raw text that supplies exactly the declared default, for the "Use default" action, or
 * undefined when there is no usable default or the input cannot send it as declared (e.g. a
 * default outside the enum, or a string default on a number input). Sending a converted value
 * would hide the type error the server reports when the input is not sent.
 */
export const defaultFieldText = (field: TestPanelField): string | undefined => {
    const value = field.schema.default;
    if (!hasUsableDefault(field.schema)) {
        return undefined;
    }
    switch (field.kind) {
        case "enum": {
            const index = (field.schema.enum ?? []).findIndex((option) => option === value);
            return index < 0 ? undefined : String(index);
        }
        case "boolean":
            return typeof value === "boolean" ? String(value) : undefined;
        case "integer":
            return Number.isSafeInteger(value) ? String(value) : undefined;
        case "number":
            return typeof value === "number" && Number.isFinite(value) ? String(value) : undefined;
        case "json":
            // The default is a JSON value, not typed text, so a string default stays a JSON string.
            return JSON.stringify(value, null, 2);
        case "string":
            return typeof value === "string" ? value : undefined;
    }
};

/**
 * What the server does with an input that is not sent, matching PromptRenderingService.
 * A default can itself fail validation, so the hint never promises a successful render.
 */
export const omittedFieldHint = (schema: VariableSchema): string => {
    const defaultText = hasUsableDefault(schema) ? JSON.stringify(schema.default) : undefined;
    if (schema.required) {
        return defaultText === undefined
            ? "Not sent. The server will report this required variable as missing."
            : `Not sent. The server uses the default ${defaultText}, but still reports this required variable as missing.`;
    }
    return defaultText === undefined
        ? "Not sent."
        : `Not sent. The server uses the default ${defaultText}.`;
};

/** A minimum/maximum the value breaks. The value is still sent, so the server's own validation shows. */
export const constraintWarning = (schema: VariableSchema, value: unknown): string | undefined => {
    if (typeof value !== "number") {
        return undefined;
    }
    if (schema.minimum !== undefined && value < schema.minimum) {
        return `Below the minimum of ${schema.minimum}. The server will report it.`;
    }
    if (schema.maximum !== undefined && value > schema.maximum) {
        return `Above the maximum of ${schema.maximum}. The server will report it.`;
    }
    return undefined;
};

/**
 * Value-based key for the template content shown in the test panel. The panel re-initializes
 * whenever this key (or the version identity) changes, which covers both an async load after
 * mount and a version switch where the new content arrives after the new version identity.
 * Because it compares by value, a parent that rebuilds equal template/variables objects on
 * every render cannot wipe in-progress user input.
 */
export const buildContentKey = (
    template: string | undefined,
    variables: Record<string, VariableSchema> | VariableSchema[] | undefined
): string => {
    return JSON.stringify([template ?? null, variables ?? null]);
};

/** Stable key for the artifact version currently shown in the Test Prompt panel. */
export const buildVersionIdentity = (groupId: string, artifactId: string, version: string): string => {
    return `${groupId}::${artifactId}::${version}`;
};

/**
 * Whether an async Render response should be applied.
 * Rejects stale responses after a newer Render starts or the viewed version changes.
 */
export const shouldAcceptRenderResponse = (
    requestId: number,
    latestRequestId: number,
    requestVersionIdentity: string,
    currentVersionIdentity: string
): boolean => {
    return requestId === latestRequestId && requestVersionIdentity === currentVersionIdentity;
};

/** Text shown when a Render request fails: ProblemDetails detail, then title, then the error message. */
export const renderErrorMessage = (err: any): string => {
    return err?.detail || err?.title || err?.message || "Error rendering prompt template";
};
