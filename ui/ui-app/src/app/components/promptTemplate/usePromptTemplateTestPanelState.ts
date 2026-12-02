import { useEffect, useMemo, useRef, useState } from "react";
import { GroupsService } from "@services/useGroupsService.ts";
import { RenderPromptResponse, RenderPromptValidationError } from "@models/RenderPromptResponse.ts";
import {
    buildContentKey,
    buildPanelFields,
    buildRenderVariables,
    buildVersionIdentity,
    defaultFieldText,
    FieldState,
    OMITTED_FIELD,
    renderErrorMessage,
    shouldAcceptRenderResponse,
    TestPanelField
} from "./PromptTemplateTestPanel.utils";
import { VariableSchema } from "./promptTemplateVariables";

export type PromptTemplateTestPanelIdentity = {
    groupId: string;
    artifactId: string;
    version: string;
};

export type UsePromptTemplateTestPanelStateArgs = PromptTemplateTestPanelIdentity & {
    template?: string;
    variables: Record<string, VariableSchema> | VariableSchema[] | undefined;
    groups: Pick<GroupsService, "renderPromptTemplate">;
};

export type PromptTemplateTestPanelState = {
    fields: TestPanelField[];
    states: Record<string, FieldState>;
    /** Parse errors of supplied inputs, by name. Render is blocked while any exist. */
    inputErrors: Record<string, string>;
    /** Output of the latest accepted Render; undefined until one succeeds, "" for empty output. */
    renderedOutput: string | undefined;
    /** Whether inputs changed after the shown result was requested. */
    isStale: boolean;
    validationErrors: RenderPromptValidationError[];
    isLoading: boolean;
    error: string;
    /** Store what the user typed or chose; editing an input also ticks its Send box. */
    setFieldText: (name: string, raw: string) => void;
    /**
     * Tick or untick Send. Unticked inputs keep their text but are not sent, so the server
     * applies its default and required checks, and invalid text there does not block Render.
     */
    setSupplied: (name: string, supplied: boolean) => void;
    /** Supply the declared default as an explicit value the user can edit. */
    applyDefault: (name: string) => void;
    doRender: () => void;
};

/**
 * Owns Test Prompt panel state, including version/content resets and stale Render guards.
 * Pure helpers are tested in PromptTemplateTestPanel.utils.test.ts; the hook's reset and
 * race behavior is tested in usePromptTemplateTestPanelState.test.tsx.
 */
export const usePromptTemplateTestPanelState = (
    args: UsePromptTemplateTestPanelStateArgs
): PromptTemplateTestPanelState => {
    // Version identity at the time of the latest reset / Render. Used to ignore stale
    // async Render resolutions after the viewed version has moved on.
    const versionIdentity = buildVersionIdentity(args.groupId, args.artifactId, args.version);
    const versionIdentityRef = useRef(versionIdentity);
    const renderRequestIdRef = useRef(0);

    const fields = useMemo(() => buildPanelFields(args.template, args.variables), [args.template, args.variables]);

    // Re-initialize when the version identity or the content (by value) changes. Comparing
    // content by value means an unmemoized parent cannot wipe in-progress input, while content
    // that arrives after mount, or after a version switch, still resets the form.
    const resetKey = `${versionIdentity}|${buildContentKey(args.template, args.variables)}`;
    const resetKeyRef = useRef(resetKey);

    // Inputs without an entry are omitted, so every input starts omitted and a reset clears the map.
    const [states, setStates] = useState<Record<string, FieldState>>({});
    const [renderedOutput, setRenderedOutput] = useState<string | undefined>(undefined);
    const [validationErrors, setValidationErrors] = useState<RenderPromptValidationError[]>([]);
    const [isLoading, setIsLoading] = useState(false);
    const [error, setError] = useState<string>("");
    // Bumped on every input change; a result remembers the revision it was requested at.
    const [inputsRevision, setInputsRevision] = useState(0);
    const [resultRevision, setResultRevision] = useState<number | undefined>(undefined);

    useEffect(() => {
        if (resetKeyRef.current === resetKey) {
            return;
        }
        resetKeyRef.current = resetKey;
        versionIdentityRef.current = versionIdentity;
        renderRequestIdRef.current += 1;
        setStates({});
        setRenderedOutput(undefined);
        setValidationErrors([]);
        setError("");
        setIsLoading(false);
        setResultRevision(undefined);
    }, [resetKey]);

    const { variables, errors: inputErrors } = useMemo(() => buildRenderVariables(fields, states), [fields, states]);

    // Any change to what is entered or sent invalidates the shown result (see isStale).
    const updateField = (name: string, update: (current: FieldState) => FieldState): void => {
        setStates(prev => ({ ...prev, [name]: update(prev[name] ?? OMITTED_FIELD) }));
        setInputsRevision(prev => prev + 1);
    };

    const setFieldText = (name: string, raw: string): void => {
        updateField(name, () => ({ supplied: true, raw }));
    };

    const setSupplied = (name: string, supplied: boolean): void => {
        updateField(name, current => ({ ...current, supplied }));
    };

    const applyDefault = (name: string): void => {
        const field = fields.find(candidate => candidate.name === name);
        const text = field ? defaultFieldText(field) : undefined;
        if (text !== undefined) {
            updateField(name, () => ({ supplied: true, raw: text }));
        }
    };

    const doRender = (): void => {
        if (Object.keys(inputErrors).length > 0) {
            return;
        }
        const requestId = ++renderRequestIdRef.current;
        const requestVersionIdentity = versionIdentityRef.current;
        const requestRevision = inputsRevision;
        setIsLoading(true);
        setError("");
        setValidationErrors([]);
        setRenderedOutput(undefined);
        setResultRevision(undefined);

        let gid: string | null = args.groupId;
        if (gid === "default") {
            gid = null;
        }

        const isCurrent = (): boolean => shouldAcceptRenderResponse(
            requestId,
            renderRequestIdRef.current,
            requestVersionIdentity,
            versionIdentityRef.current
        );

        args.groups.renderPromptTemplate(gid, args.artifactId, args.version, variables)
            .then((response: RenderPromptResponse) => {
                if (!isCurrent()) {
                    return;
                }
                setRenderedOutput(response.rendered ?? "");
                setValidationErrors(response.validationErrors ?? []);
                setResultRevision(requestRevision);
            })
            .catch((err: any) => {
                if (!isCurrent()) {
                    return;
                }
                setError(renderErrorMessage(err));
                setResultRevision(requestRevision);
            })
            .finally(() => {
                if (!isCurrent()) {
                    return;
                }
                setIsLoading(false);
            });
    };

    return {
        fields,
        states,
        inputErrors,
        renderedOutput,
        isStale: resultRevision !== undefined && resultRevision !== inputsRevision,
        validationErrors,
        isLoading,
        error,
        setFieldText,
        setSupplied,
        applyDefault,
        doRender
    };
};
