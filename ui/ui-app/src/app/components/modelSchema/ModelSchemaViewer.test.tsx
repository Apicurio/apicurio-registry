// @vitest-environment jsdom
import "@testing-library/jest-dom/vitest";
import { afterEach, describe, expect, it } from "vitest";
import { cleanup, render, screen } from "@testing-library/react";
import { ModelSchemaViewer } from "./ModelSchemaViewer";

afterEach(cleanup);

describe("ModelSchemaViewer", () => {
    it("shows the deprecation banner while keeping existing model schema details visible", () => {
        render(
            <ModelSchemaViewer
                modelSchema={{
                    modelId: "sentiment-classifier",
                    provider: "acme",
                    version: "1.0.0",
                    description: "Classifies text sentiment"
                }}
            />
        );

        const banner = screen.getByTestId("model-schema-deprecation-banner");
        expect(banner).toHaveTextContent("Deprecated artifact type");
        expect(banner).toHaveTextContent("deprecated since 3.5.0");
        expect(banner).toHaveTextContent("removal in 4.0");
        expect(screen.getByText("sentiment-classifier")).toBeInTheDocument();
        expect(screen.getByText("acme")).toBeInTheDocument();
        expect(screen.getByText("Classifies text sentiment")).toBeInTheDocument();
    });
});
