package dev.casebook;

import java.util.Set;

/**
 * Something that does not add up.
 *
 * @param code    fixed name, unique among all investigators
 * @param sources whose answers it rests on; when one of them changes, the finding is withdrawn
 * @param advice  what a person should do about it; Casebook never does it itself
 */
record Finding(String code, Set<Source> sources, String statement, String advice) {
}
