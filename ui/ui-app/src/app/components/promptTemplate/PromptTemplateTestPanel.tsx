import { FunctionComponent, ReactNode } from "react";
import "./PromptTemplateTestPanel.css";
import {
    ActionGroup,
    Alert,
    Button,
    Card,
    CardBody,
    CardHeader,
    CardTitle,
    Checkbox,
    Form,
    FormGroup,
    FormSelect,
    FormSelectOption,
    HelperText,
    HelperTextItem,
    Label,
    Spinner,
    TextArea,
    TextInput,
    Title
} from "@patternfly/react-core";
import { VariableSchema } from "./promptTemplateVariables";
import { useGroupsService } from "@services/useGroupsService.ts";
import {
    constraintWarning,
    defaultFieldText,
    FieldState,
    fieldStateOf,
    omittedFieldHint,
    ownEntry,
    parseFieldValue,
    TestPanelField
} from "./PromptTemplateTestPanel.utils";
import { usePromptTemplateTestPanelState } from "./usePromptTemplateTestPanelState";

export type PromptTemplateTestPanelProps = {
    groupId: string;
    artifactId: string;
    version: string;
    template?: string;
    variables: Record<string, VariableSchema> | VariableSchema[] | undefined;
    className?: string;
};

const sourceLabel = (source: TestPanelField["source"]): { text: string; color: "grey" | "orange" } | undefined => {
    if (source === "detected") {
        return { text: "not in schema", color: "orange" };
    }
    if (source === "declared") {
        return { text: "unused", color: "grey" };
    }
    return undefined;
};

const optionLabel = (option: unknown): string => {
    return typeof option === "string" ? option : JSON.stringify(option);
};

export const PromptTemplateTestPanel: FunctionComponent<PromptTemplateTestPanelProps> = (props: PromptTemplateTestPanelProps) => {
    const groups = useGroupsService();

    const {
        fields,
        states,
        inputErrors,
        renderedOutput,
        isStale,
        validationErrors,
        isLoading,
        error,
        setFieldText,
        setSupplied,
        applyDefault,
        doRender
    } = usePromptTemplateTestPanelState({
        groupId: props.groupId,
        artifactId: props.artifactId,
        version: props.version,
        template: props.template,
        variables: props.variables,
        groups
    });

    const hasInputErrors = Object.keys(inputErrors).length > 0;

    const renderControl = (field: TestPanelField, state: FieldState): ReactNode => {
        const id = `var-${field.name}`;
        const validated = ownEntry(inputErrors, field.name) ? "error" : "default";
        const placeholder = !state.supplied && state.raw === "" ? "Not sent" : undefined;

        switch (field.kind) {
            case "boolean":
                return (
                    <Checkbox
                        id={id}
                        label="true"
                        isChecked={state.raw === "true"}
                        onChange={(_event, checked) => setFieldText(field.name, checked ? "true" : "false")}
                        aria-label={field.name}
                    />
                );
            case "enum":
                return (
                    <FormSelect
                        id={id}
                        value={state.raw}
                        onChange={(_event, val) => setFieldText(field.name, val)}
                        aria-label={field.name}
                        validated={validated}
                    >
                        <FormSelectOption key="none" value="" label="Choose a value" />
                        {(field.schema.enum ?? []).map((option, i) => (
                            <FormSelectOption key={i} value={String(i)} label={optionLabel(option)} />
                        ))}
                    </FormSelect>
                );
            case "json":
                return (
                    <TextArea
                        id={id}
                        value={state.raw}
                        onChange={(_event, val) => setFieldText(field.name, val)}
                        aria-label={field.name}
                        placeholder={placeholder}
                        rows={3}
                        validated={validated}
                    />
                );
            default:
                // Numbers are typed as text, so partial input such as "-" or "1." is kept as typed.
                return (
                    <TextInput
                        id={id}
                        type="text"
                        inputMode={field.kind === "integer" ? "numeric" : field.kind === "number" ? "decimal" : undefined}
                        value={state.raw}
                        onChange={(_event, val) => setFieldText(field.name, val)}
                        aria-label={field.name}
                        placeholder={placeholder}
                        validated={validated}
                    />
                );
        }
    };

    const renderHelp = (field: TestPanelField, state: FieldState): ReactNode => {
        const items: ReactNode[] = [];
        const parsed = parseFieldValue(field, state.raw);
        const inputError = ownEntry(inputErrors, field.name);
        if (!state.supplied) {
            items.push(<HelperTextItem key="omitted">{omittedFieldHint(field.schema)}</HelperTextItem>);
            if ("error" in parsed && state.raw !== "") {
                items.push(<HelperTextItem key="kept">This text is not valid yet. It is kept, but not sent.</HelperTextItem>);
            }
        } else if (inputError) {
            items.push(<HelperTextItem key="input" variant="error">{inputError}</HelperTextItem>);
        } else if ("value" in parsed) {
            const warning = constraintWarning(field.schema, parsed.value);
            if (warning) {
                items.push(<HelperTextItem key="constraint" variant="warning">{warning}</HelperTextItem>);
            }
            if (field.kind === "string" && parsed.value === "") {
                items.push(<HelperTextItem key="sends">Sends an empty string.</HelperTextItem>);
            } else if (field.kind === "boolean" || parsed.value === null) {
                items.push(<HelperTextItem key="sends">{`Sends ${String(parsed.value)}.`}</HelperTextItem>);
            }
        }
        validationErrors
            .filter(ve => ve.variableName === field.name)
            .forEach((ve, i) => items.push(
                <HelperTextItem key={`server-${i}`} variant="error">{`Server: ${ve.message}`}</HelperTextItem>
            ));
        return <HelperText>{items}</HelperText>;
    };

    const renderSendControls = (field: TestPanelField, state: FieldState): ReactNode => {
        const defaultText = defaultFieldText(field);
        const canUseDefault = defaultText !== undefined && !(state.supplied && state.raw === defaultText);
        return (
            <div className="test-panel-field-actions">
                <Checkbox
                    id={`send-${field.name}`}
                    label="Send"
                    aria-label={`Send ${field.name}`}
                    isChecked={state.supplied}
                    onChange={(_event, checked) => setSupplied(field.name, checked)}
                />
                {canUseDefault && (
                    <Button
                        variant="link"
                        isInline
                        aria-label={`Use default for ${field.name}`}
                        onClick={() => applyDefault(field.name)}
                    >
                        Use default
                    </Button>
                )}
            </div>
        );
    };

    const renderLabel = (field: TestPanelField): ReactNode => {
        const base = field.schema.description ? `${field.name} - ${field.schema.description}` : field.name;
        const indicator = sourceLabel(field.source);
        if (!indicator) {
            return base;
        }
        return (
            <span className="label-inline">
                <span>{base}</span>
                <Label color={indicator.color} isCompact>
                    {indicator.text}
                </Label>
            </span>
        );
    };

    return (
        <Card className={`prompt-template-test-panel ${props.className || ""}`}>
            <CardHeader>
                <CardTitle>
                    <Title headingLevel="h3" size="md">Test Prompt</Title>
                </CardTitle>
                <p className="test-panel-scope">
                    Renders the stored version {props.version}. Unsaved draft edits are not included.
                    Only inputs marked Send are sent; the server applies defaults to the rest.
                </p>
            </CardHeader>
            <CardBody>
                <Form className="test-panel-form">
                    {fields.map((field) => {
                        const state = fieldStateOf(states, field.name);
                        return (
                            <FormGroup
                                key={`${field.source}-${field.name}`}
                                label={renderLabel(field)}
                                isRequired={!!field.schema.required}
                                fieldId={`var-${field.name}`}
                            >
                                {renderControl(field, state)}
                                {renderSendControls(field, state)}
                                {renderHelp(field, state)}
                            </FormGroup>
                        );
                    })}
                    <ActionGroup>
                        <Button
                            variant="primary"
                            onClick={doRender}
                            isDisabled={isLoading || hasInputErrors}
                            isLoading={isLoading}
                        >
                            Render
                        </Button>
                    </ActionGroup>
                    {hasInputErrors && (
                        <HelperText>
                            <HelperTextItem variant="error">
                                Fix the invalid inputs above, or untick Send, to render.
                            </HelperTextItem>
                        </HelperText>
                    )}
                </Form>

                {isLoading && <Spinner size="md" />}

                {isStale && (
                    <Alert
                        variant="info"
                        isInline
                        title="Inputs changed after this result. Render again to update it."
                        className="validation-errors"
                    />
                )}

                {error && (
                    <Alert variant="danger" title="Render Error" className="validation-errors">
                        {error}
                    </Alert>
                )}

                {validationErrors.length > 0 && (
                    <Alert variant="warning" title="Validation Errors" className="validation-errors">
                        <ul>
                            {validationErrors.map((ve, i) => (
                                <li key={i}>
                                    {ve.variableName ? `${ve.variableName}: ` : ""}
                                    {ve.message}
                                    {ve.expectedType && ve.actualType && (
                                        <span style={{ color: "var(--pf-t--global--color--600)", marginLeft: "0.5rem" }}>
                                            (Expected: {ve.expectedType}, Actual: {ve.actualType})
                                        </span>
                                    )}
                                </li>
                            ))}
                        </ul>
                    </Alert>
                )}

                {renderedOutput !== undefined && (
                    <>
                        <Title headingLevel="h4" size="md" style={{ marginTop: "16px" }}>Rendered Output</Title>
                        {renderedOutput === "" ? (
                            <p className="rendered-output-empty">Rendered successfully. The output is empty.</p>
                        ) : (
                            <div className="rendered-output">{renderedOutput}</div>
                        )}
                    </>
                )}
            </CardBody>
        </Card>
    );
};
