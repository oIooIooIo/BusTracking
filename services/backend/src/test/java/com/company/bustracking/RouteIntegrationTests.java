package com.company.bustracking;

import static org.junit.jupiter.api.Assertions.*;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.company.bustracking.api.RidePlanningApi;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class RouteIntegrationTests {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate db;
    @Autowired RidePlanningApi planning;

    @Test
    void stopsRemainEditableWithoutRouteManagement() throws Exception {
        String created=mvc.perform(post("/api/admin/v1/stops").with(httpBasic("admin","admin123"))
            .contentType(MediaType.APPLICATION_JSON).content("""
                {"name":"Stop A","latitude":10.8,"longitude":106.6,"radiusMeters":100,"active":true}
                """))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.code",matchesPattern("STOP-[0-9]+")))
            .andReturn().getResponse().getContentAsString();
        String id=mapper.readTree(created).get("id").asText();
        mvc.perform(put("/api/admin/v1/stops/"+id).with(httpBasic("admin","admin123"))
            .contentType(MediaType.APPLICATION_JSON).content("""
                {"name":"Updated stop","latitude":10.8,"longitude":106.6,"radiusMeters":100,"active":true}
                """))
            .andExpect(status().isOk()).andExpect(jsonPath("$.name",is("Updated stop")));
    }

    @Test
    void retiredRouteEndpointsAreUnavailableAndAbsentFromOpenApi() throws Exception {
        String id=UUID.randomUUID().toString();
        for(String path:List.of("/routes","/routes/"+id,"/stops/"+id+"/routes","/buses/"+id+"/routes")) {
            mvc.perform(get("/api/admin/v1"+path).with(httpBasic("admin","admin123")))
                .andExpect(status().isNotFound());
            mvc.perform(put("/api/admin/v1"+path).with(httpBasic("admin","admin123"))
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        }
        mvc.perform(post("/api/admin/v1/routes").with(httpBasic("admin","admin123"))
            .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isNotFound());
        mvc.perform(put("/api/admin/v1/planning/shifts/"+id+"/fixed-members")
            .with(httpBasic("admin","admin123")).contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isNotFound());

        JsonNode spec=mapper.readTree(mvc.perform(get("/v3/api-docs"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        var paths=spec.path("paths");
        for(String path:List.of("/routes","/routes/{routeId}","/stops/{stopId}/routes","/buses/{busId}/routes"))
            assertFalse(paths.has("/api/admin/v1"+path));
        assertFalse(paths.has("/api/admin/v1/planning/shifts/{id}/fixed-members"));
        assertTrue(paths.path("/api/admin/v1/planning/shifts/{id}/passengers").has("put"));
        JsonNode shift=spec.path("components").path("schemas").path("Shift");
        assertFalse(shift.path("properties").has("routeId"));
        assertFalse(shift.path("properties").has("weekdays"));
        assertTrue(shift.path("properties").has("stopIds"));
        assertTrue(mapper.convertValue(shift.path("required"),List.class).contains("stopIds"));
    }

    @Test
    void renamedPassengersEndpointAddsAndRemovesMembers() throws Exception {
        UUID bus=UUID.randomUUID(),employee=UUID.randomUUID();
        db.update("insert into bus(id,code,name) values(?,?,?)",bus,bus.toString(),"Test bus");
        db.update("insert into employee(id,employee_no,name,card_sn) values(?,?,?,?)",
            employee,employee.toString(),"Test rider",employee.toString());
        List<UUID> stops=List.of(UUID.randomUUID(),UUID.randomUUID());
        for(UUID stop:stops) db.update("insert into stop(id,code,name,latitude,longitude) values(?,?,?,0,0)",
            stop,stop.toString(),"Test stop");
        LocalDate today=LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        UUID shift=planning.shift(new RidePlanningApi.Shift("Test","INBOUND",today,today.plusDays(7),
            LocalTime.of(7,20),LocalTime.of(7,10),LocalTime.of(8,10),Set.of(bus),Set.of(),Set.of(),Set.of(),stops));
        String path="/api/admin/v1/planning/shifts/"+shift+"/passengers";
        for(boolean include:List.of(true,false)) {
            mvc.perform(put(path).with(httpBasic("admin","admin123")).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("start",today.toString(),"employeeIds",List.of(employee),"include",include))))
                .andExpect(status().isOk());
            assertEquals(include?1:0,planning.members(shift,today).size());
        }
        assertFalse(planning.shiftDetails(shift,today).containsKey("route_id"));
        assertFalse(planning.shiftDetails(shift,today).containsKey("weekdays"));
        assertFalse(planning.shifts(today).stream().filter(row->shift.equals(row.get("id")))
            .findFirst().orElseThrow().containsKey("route_id"));
    }

    @Test
    void routePermissionStorageAndEndpointsRemainRemoved() throws Exception {
        assertNull(db.queryForObject("select to_regclass('public.route_employee_permission')::text",String.class));
        mvc.perform(get("/api/admin/v1/routes/"+UUID.randomUUID()+"/permissions")
            .with(httpBasic("admin","admin123"))).andExpect(status().isNotFound());
    }
}
