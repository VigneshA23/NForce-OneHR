package com.nforce.onehr.service.revert;

import com.nforce.onehr.entity.User;

import java.time.Instant;

/** Who is reverting (or redoing), why, and when — passed to the module handler that performs the change. */
public record RevertContext(User actor, String reason, RevertKind kind, Instant at) {}
