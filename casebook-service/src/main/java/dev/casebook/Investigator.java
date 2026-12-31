package dev.casebook;

import java.util.List;

/** One specialist. To add a check, add a component that implements this. It must give the same answer for the same evidence. */
interface Investigator {

    List<Finding> examine(Evidence evidence);
}
