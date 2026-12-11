package uk.appsthatmatter.koonj.server.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.appsthatmatter.koonj.server.entity.ProviderType;
import uk.appsthatmatter.koonj.server.entity.StorageRole;

import java.util.UUID;

@Schema(description = "Catalog location and, for archive targets, the bucket or container for building object URIs")
public record CatalogLocationResponse(UUID id, String name, String connectorId, String preset, String presetName,
                                      String storageKind, ProviderType providerType,
                                      StorageRole role, String bucket, boolean active) {}
