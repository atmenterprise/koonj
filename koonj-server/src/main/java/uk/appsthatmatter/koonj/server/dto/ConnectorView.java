package uk.appsthatmatter.koonj.server.dto;

import uk.appsthatmatter.koonj.server.entity.StorageConnection;

/** How a connection's connector presents it: the preset's name and whether it is mounted or object storage. */
public record ConnectorView(String presetName, String storageKind) {
    static String presetName(ConnectorView view, StorageConnection connection) {
        return view != null ? view.presetName() : connection.getConnectorId();
    }

    static String kind(ConnectorView view) {
        return view == null ? null : view.storageKind();
    }
}
