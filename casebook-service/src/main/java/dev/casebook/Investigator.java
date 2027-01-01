package dev.casebook;

import java.util.List;

/**
 * Looks for mismatches. Most need no code, see {@link ConfiguredRules}; for one that does, add a component that implements this.
 * It must give the same answer for the same evidence.
 */
interface Investigator {

    List<Finding> examine(Evidence evidence);
}
