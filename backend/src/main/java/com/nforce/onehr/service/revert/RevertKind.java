package com.nforce.onehr.service.revert;

/** A revert undoes a journaled operation; a redo re-applies it once after a revert. */
public enum RevertKind { REVERT, REDO }
