package com.fundoo.notes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fundoo.notes.entity.User;
import com.fundoo.notes.repository.NoteRepository;
import com.fundoo.notes.repository.UserRepository;
import com.fundoo.notes.support.ExcelTestFiles;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * End-to-end integration tests verifying the full Spring Boot request lifecycle
 * (Controllers -> Services -> Repositories -> H2 Database -> JWT & BCrypt)
 * without mocking core application layers.
 *
 * @author CH. Deepanwitha
 */
@SpringBootTest
class FundooNotesIntegrationTest {

    private static final String XLSX_MEDIA_TYPE =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private MockMvc mockMvc;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private NoteRepository noteRepository;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
        noteRepository.deleteAll();
        userRepository.deleteAll();
    }

    @AfterEach
    void tearDown() {
        noteRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void testEndToEndUserAuthAndNotesLifecycle() throws Exception {
        // 1. Register a user
        String registerPayload = """
                {
                  "firstName": "Deepanwitha",
                  "lastName": "CH",
                  "email": "Deepanwitha@Example.com",
                  "password": "Password123"
                }
                """;
        mockMvc.perform(post("/api/users/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value("deepanwitha@example.com"))
                .andExpect(jsonPath("$.password").doesNotExist());

        User savedUser = userRepository.findByEmail("deepanwitha@example.com").orElseThrow();
        assertNotEquals("Password123", savedUser.getPassword());
        assertTrue(savedUser.getPassword().startsWith("$2"));

        // 2. Duplicate registration returns 409 Conflict
        mockMvc.perform(post("/api/users/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerPayload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));

        // 3. Login with wrong password returns 401
        mockMvc.perform(post("/api/users/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"deepanwitha@example.com\",\"password\":\"WrongPass1\"}"))
                .andExpect(status().isUnauthorized());

        // 4. Login with valid credentials returns real JWT
        MvcResult loginResult = mockMvc.perform(post("/api/users/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"deepanwitha@example.com\",\"password\":\"Password123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Login successful"))
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andReturn();

        JsonNode loginJson = objectMapper.readTree(loginResult.getResponse().getContentAsString());
        String bearerToken = "Bearer " + loginJson.get("token").asText();

        // 5. Protected endpoints reject missing or invalid tokens
        mockMvc.perform(get("/api/notes"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/notes")
                        .header("Authorization", "Bearer invalid.jwt.token"))
                .andExpect(status().isUnauthorized());

        // 6. Create two notes
        MvcResult note1Result = mockMvc.perform(post("/api/notes")
                        .header("Authorization", bearerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"First Note\",\"description\":\"Normal note\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value("First Note"))
                .andReturn();
        long note1Id = objectMapper.readTree(note1Result.getResponse().getContentAsString()).get("id").asLong();

        MvcResult note2Result = mockMvc.perform(post("/api/notes")
                        .header("Authorization", bearerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Second Note\",\"description\":\"Will be pinned\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        long note2Id = objectMapper.readTree(note2Result.getResponse().getContentAsString()).get("id").asLong();

        // 7. Pin second note -> dashboard returns pinned note first
        mockMvc.perform(patch("/api/notes/" + note2Id + "/pin")
                        .header("Authorization", bearerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pinned").value(true));

        mockMvc.perform(get("/api/notes")
                        .header("Authorization", bearerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(note2Id))
                .andExpect(jsonPath("$[0].pinned").value(true));

        // 8. Archive second note -> unpinned and excluded from active dashboard; toggle back restores it
        mockMvc.perform(patch("/api/notes/" + note2Id + "/archive")
                        .header("Authorization", bearerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.archived").value(true))
                .andExpect(jsonPath("$.pinned").value(false));

        mockMvc.perform(get("/api/notes")
                        .header("Authorization", bearerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(note1Id));

        mockMvc.perform(patch("/api/notes/" + note2Id + "/archive")
                        .header("Authorization", bearerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.archived").value(false));

        // 9. Trash first note -> pinning trashed note returns 400; untrash restores it
        mockMvc.perform(patch("/api/notes/" + note1Id + "/trash")
                        .header("Authorization", bearerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trashed").value(true));

        mockMvc.perform(patch("/api/notes/" + note1Id + "/pin")
                        .header("Authorization", bearerToken))
                .andExpect(status().isBadRequest());

        mockMvc.perform(patch("/api/notes/" + note1Id + "/trash")
                        .header("Authorization", bearerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trashed").value(false));

        // 10. User isolation: another user receives 404 when accessing note1
        mockMvc.perform(post("/api/users/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"firstName\":\"Other\",\"lastName\":\"User\",\"email\":\"other@example.com\",\"password\":\"Password123\"}"))
                .andExpect(status().isCreated());

        MvcResult otherLogin = mockMvc.perform(post("/api/users/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"other@example.com\",\"password\":\"Password123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String otherToken = "Bearer " + objectMapper.readTree(otherLogin.getResponse().getContentAsString())
                .get("token").asText();

        mockMvc.perform(patch("/api/notes/" + note1Id + "/pin")
                        .header("Authorization", otherToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void testEndToEndExcelImportAndTrashCleanupBatchEndpoints() throws Exception {
        // Seed user for Excel import ownership lookup
        mockMvc.perform(post("/api/users/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"firstName\":\"Deepanwitha\",\"lastName\":\"CH\",\"email\":\"deepanwitha@example.com\",\"password\":\"Password123\"}"))
                .andExpect(status().isCreated());

        MvcResult loginResult = mockMvc.perform(post("/api/users/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"deepanwitha@example.com\",\"password\":\"Password123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String bearerToken = "Bearer " + objectMapper.readTree(loginResult.getResponse().getContentAsString())
                .get("token").asText();

        // 1. Import notes via Excel upload endpoint
        MockMultipartFile excelFile = new MockMultipartFile(
                "file",
                "notes.xlsx",
                XLSX_MEDIA_TYPE,
                ExcelTestFiles.workbook(
                        new String[]{"Imported Note", "From Excel", "deepanwitha@example.com", "yes", "no"},
                        new String[]{"", "Skipped row", "deepanwitha@example.com", "no", "no"}
                )
        );

        mockMvc.perform(multipart("/api/batch/import/notes").file(excelFile))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.notesImported").value(1))
                .andExpect(jsonPath("$.rowsSkipped").value(1));

        // 2. Verify imported note is visible on user's dashboard, then trash it
        MvcResult notesResult = mockMvc.perform(get("/api/notes")
                        .header("Authorization", bearerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].title").value("Imported Note"))
                .andReturn();

        long importedId = objectMapper.readTree(notesResult.getResponse().getContentAsString())
                .get(0).get("id").asLong();

        mockMvc.perform(patch("/api/notes/" + importedId + "/trash")
                        .header("Authorization", bearerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trashed").value(true));

        // 3. Run trash cleanup batch job with retentionDays=0 -> deletes the trashed note
        mockMvc.perform(post("/api/batch/run").param("retentionDays", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.notesDeleted").value(1));

        assertEquals(0, noteRepository.count());
    }
}
