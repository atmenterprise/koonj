package uk.appsthatmatter.koonj.server.security;

public final class PermissionRules {
    private static final String CHECK = "@rolePermissions.allows(authentication, '";
    private static final String END = "')";
    public static final String CATALOG_VIEW = CHECK + "CATALOG_VIEW" + END;
    public static final String CATALOG_OPERATE = CHECK + "CATALOG_OPERATE" + END;
    public static final String TRANSFER_RUN = CHECK + "TRANSFER_RUN" + END;
    public static final String TRANSFER_PURGE = CHECK + "TRANSFER_PURGE" + END;
    public static final String ACTIVITY_VIEW = CHECK + "ACTIVITY_VIEW" + END;
    public static final String ACTIVITY_CONTROL = CHECK + "ACTIVITY_CONTROL" + END;
    public static final String STORAGE_VIEW = CHECK + "STORAGE_VIEW" + END;
    public static final String STORAGE_MANAGE = CHECK + "STORAGE_MANAGE" + END;
    public static final String POLICY_MANAGE = CHECK + "POLICY_MANAGE" + END;
    public static final String OBSERVABILITY_VIEW = CHECK + "OBSERVABILITY_VIEW" + END;
    public static final String INTEGRATIONS_MANAGE = CHECK + "INTEGRATIONS_MANAGE" + END;
    public static final String PROJECTS_MANAGE = CHECK + "PROJECTS_MANAGE" + END;
    public static final String CONNECTOR_INSTALL = CHECK + "CONNECTOR_INSTALL" + END;
    public static final String CONNECTOR_ENABLE = CHECK + "CONNECTOR_ENABLE" + END;

    public static final String CATALOG_SCAN = CATALOG_OPERATE + " or " + STORAGE_MANAGE;
    public static final String CONNECTION_HEALTH = CATALOG_VIEW + " or " + STORAGE_VIEW;
    public static final String TRANSFER_LIMITS_VIEW = STORAGE_VIEW + " or " + STORAGE_MANAGE;
    public static final String POLICY_READ = CATALOG_VIEW + " or " + POLICY_MANAGE;
    public static final String ARCHIVE = TRANSFER_RUN + " and (#request.archiveMode().name() != 'PURGE' or " + TRANSFER_PURGE + ")";
    public static final String ARCHIVE_UNUSED = CATALOG_VIEW + " and " + ARCHIVE;
    public static final String JOB_CONTROL = ACTIVITY_VIEW + " and " + ACTIVITY_CONTROL;

    public static final String AUTOMATION_VIEW = ACTIVITY_VIEW + " or " + POLICY_MANAGE;
    public static final String AUTOMATION_PREVIEW = CATALOG_VIEW + " and " + POLICY_MANAGE;
    public static final String AUTOMATION_STOP = POLICY_MANAGE + " or (" + JOB_CONTROL + ")";
    private static final String AUTOMATION_RUN = AUTOMATION_PREVIEW + " and " + TRANSFER_RUN;
    private static final String SAVED_POLICY = "(!@policyService.purges(#id) or " + TRANSFER_PURGE + ")";
    private static final String SUBMITTED_POLICY = "(!#request.definition().purges() or " + TRANSFER_PURGE + ")";
    public static final String AUTOMATION_CREATE = AUTOMATION_RUN + " and " + SUBMITTED_POLICY;
    public static final String AUTOMATION_UPDATE = AUTOMATION_CREATE + " and " + SAVED_POLICY;
    public static final String AUTOMATION_START = AUTOMATION_RUN + " and " + SAVED_POLICY;
    /** Anyone who manages policies can turn one off. */
    public static final String AUTOMATION_ENABLE = POLICY_MANAGE + " and (!#request.enabled() or (" + AUTOMATION_START + "))";

    private PermissionRules() {}
}
