package com.ieee.evaluator.synctrace.validation.model;

import jakarta.persistence.*;

/**
 * One visit by a teacher to the Overview page (all teams as cards). Shown next to T6 as
 * "overview time" but given to no team, because the page covers every team at once.
 */
@Entity
@Table(name = "validation_overview_sessions")
public class OverviewSession extends HeartbeatSession {

    /** The page value the Overview's beats carry. */
    public static final String PAGE = "overview";
}
