package io.github.mojtaba98mz.bullion.systemtest;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;

/** Starts the stack once; after every test checks the invariants and clears every injected fault. */
abstract class SystemTestSupport {

    @BeforeAll
    static void stack() {
        Stack.ensureStarted();
    }

    @AfterEach
    void invariantsHoldAndFaultsAreCleared() {
        try {
            Faults.clear();
            LpAdmin.clearFaults();
        } finally {
            InvariantChecker.assertAll();
        }
    }

    /** A fresh customer per test, so tests never see each other's balances. */
    static String customer(String name) {
        return name + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}
