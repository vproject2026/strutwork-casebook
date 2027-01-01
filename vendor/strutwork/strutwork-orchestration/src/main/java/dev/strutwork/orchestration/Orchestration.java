package dev.strutwork.orchestration;

import java.util.List;

/** Parsed form of one orchestration file. */
public record Orchestration(String serviceId, Chain steps, List<Mapping> response) {

    public sealed interface Node permits Chain, Parallel, Call {
    }

    /** Runs in order and stops at the first failure. */
    public record Chain(List<Node> nodes) implements Node {
    }

    /** Runs at the same time and waits for every branch, even when one fails. */
    public record Parallel(List<Node> nodes) implements Node {
    }

    /**
     * @param service    service id, or the topic for {@code event}, or the path for {@code external}
     * @param target     remote application or adapter id, where the protocol needs one
     * @param key        path of the event key for {@code event}
     * @param optional   true to continue without a result when the call fails
     * @param idempotent true when the call may be retried
     */
    public record Call(String id, String service, String protocol, String target, String key, boolean optional,
                       boolean idempotent, List<Mapping> mappings, Compensation compensation) implements Node {
    }

    /** Undoes a call through the same protocol and target. Must be safe to repeat and to run when there is nothing to undo. */
    public record Compensation(String service, List<Mapping> mappings) {
    }

    /** Copies {@code from}, a path into the orchestration state, or the literal {@code value}, to {@code to}. */
    public record Mapping(String to, String from, String value) {
    }
}
