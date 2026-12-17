package io.nexusintelligence.m12.audit;

import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Map;

@Path("/api/v1/audit")
@Produces(MediaType.APPLICATION_JSON)
public class AuditResource {

    @Inject
    AuditService auditService;

    @GET
    public Response list(@QueryParam("limit") @DefaultValue("100") int limit,
                         @QueryParam("entityType") String entityType) {
        List<Map<String, Object>> logs = auditService.listRecent(limit, entityType);
        return Response.ok(Map.of("items", logs, "total", logs.size())).build();
    }
}
