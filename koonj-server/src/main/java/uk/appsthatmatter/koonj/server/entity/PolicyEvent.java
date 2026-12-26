package uk.appsthatmatter.koonj.server.entity;

/** What a policy can notify its channels about. */
public enum PolicyEvent {
    STARTED, SUCCEEDED,
    /** The run failed in full or in part, was stopped, or was skipped. */
    FAILED,
    NO_MATCHES
}
