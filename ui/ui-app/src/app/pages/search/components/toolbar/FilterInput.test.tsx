// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { EnhancedFilterType, FilterInput } from "./FilterInput";

const NAME: EnhancedFilterType = { value: "name", label: "Name", testId: "filter-name", type: "text" };
const DESCRIPTION: EnhancedFilterType = {
    value: "description", label: "Description", testId: "filter-description", type: "text"
};
const STATE: EnhancedFilterType = {
    value: "state",
    label: "State",
    testId: "filter-state",
    type: "select",
    options: [
        { value: "ENABLED", label: "Enabled" },
        { value: "DISABLED", label: "Disabled" }
    ],
    noSelectionLabel: "Select a state"
};
const FILTER_TYPES: EnhancedFilterType[] = [NAME, DESCRIPTION, STATE];

describe("FilterInput", () => {
    const onAddCriteria = vi.fn();

    const typeValue = (value: string): void => {
        fireEvent.change(screen.getByTestId("chip-filter-value"), { target: { value } });
    };
    const chooseFilter = async (filterType: EnhancedFilterType): Promise<void> => {
        fireEvent.click(screen.getByTestId("chip-filter-select"));
        fireEvent.click(await screen.findByTestId(filterType.testId!));
    };
    const search = (): void => {
        fireEvent.click(screen.getByTestId("chip-filter-search"));
    };

    beforeEach(() => {
        onAddCriteria.mockClear();
        render(<FilterInput filterTypes={FILTER_TYPES} onAddCriteria={onAddCriteria} />);
    });

    afterEach(cleanup);

    it("submits the typed text for a text filter", () => {
        typeValue("invoice");
        search();
        expect(onAddCriteria.mock.calls).toEqual([[{ filterBy: NAME, filterValue: "invoice" }]]);
    });

    it("does not submit text typed for another filter when no option is selected", async () => {
        typeValue("invoice");
        await chooseFilter(STATE);
        search();
        expect(onAddCriteria).not.toHaveBeenCalled();
    });

    it("does not preselect an option that matches text typed for another filter", async () => {
        typeValue("DISABLED");
        await chooseFilter(STATE);
        expect(screen.getByTestId("chip-filter-value-select").textContent).toBe("Select a state");
    });

    it("submits an option as soon as it is selected", async () => {
        typeValue("invoice");
        await chooseFilter(STATE);
        fireEvent.click(screen.getByTestId("chip-filter-value-select"));
        fireEvent.click(await screen.findByTestId("filter-option-ENABLED"));
        expect(onAddCriteria.mock.calls).toEqual([[{ filterBy: STATE, filterValue: "ENABLED" }]]);
    });

    it("keeps the typed text when switching to another text filter", async () => {
        typeValue("invoice");
        await chooseFilter(DESCRIPTION);
        search();
        expect(onAddCriteria.mock.calls).toEqual([[{ filterBy: DESCRIPTION, filterValue: "invoice" }]]);
    });
});
