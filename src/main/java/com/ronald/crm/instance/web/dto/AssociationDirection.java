package com.ronald.crm.instance.web.dto;

/**
 * Disambiguates which way to navigate an association when the path schema alone can't tell:
 * a self-referencing bidirectional association has the same schema on both sides.
 */
public enum AssociationDirection {
    FORWARD,
    INVERSE
}
