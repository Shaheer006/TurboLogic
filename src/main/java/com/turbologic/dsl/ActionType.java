package com.turbologic.dsl;

/** The actions a TurboDSL rule may perform, each with the number of arguments it takes. */
public enum ActionType {
    VETO(1),
    ENFORCE(1),
    PROPOSE_PIT(2),
    HOLD_POSITION(1),
    SET_MODE(1),
    RADIO(1);

    private final int argumentCount;

    ActionType(int argumentCount) {
        this.argumentCount = argumentCount;
    }

    /**
     * Returns how many arguments this action takes.
     *
     * <p><b>Preconditions:</b> none.
     * <p><b>Postconditions:</b> the result is at least 1.
     *
     * @return the required argument count
     */
    public int argumentCount() {
        return argumentCount;
    }
}
