package ro.upt.laundry.core;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import ro.upt.laundry.core.repository.UserRepository;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class CoreServiceApplicationTests {
	@Autowired MockMvc mvc;
	@Autowired UserRepository users;

	@Test
	void contextLoads() {
	}

	@Test
	@Transactional
	void studentRegistrationRequiresCsrfAndNeverGrantsAdministratorAccess() throws Exception {
		String email = UUID.randomUUID() + "@example.test";
		String password = "test-student-password";
		String registration = """
				{"firstName":"Ana Maria","lastName":"Pop Test","email":"%s","password":"%s",
				"passwordConfirmation":"%s","role":"ADMIN"}
				""".formatted(email, password, password);
		var csrfResponse = mvc.perform(get("/auth/csrf")).andExpect(status().isOk()).andReturn();
		var session = (MockHttpSession) csrfResponse.getRequest().getSession(false);
		String csrf = JsonMapper.builder().build().readTree(csrfResponse.getResponse().getContentAsString())
				.get("token").asString();
		mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON).content(registration))
				.andExpect(status().isForbidden());
		mvc.perform(post("/auth/register").session(session).header("X-CSRF-TOKEN", csrf)
				.contentType(MediaType.APPLICATION_JSON).content(registration))
				.andExpect(status().isCreated());
		assertNotEquals(password, users.findByEmailIgnoreCase(email).orElseThrow().getPasswordHash());
		mvc.perform(post("/auth/register").session(session).header("X-CSRF-TOKEN", csrf)
				.contentType(MediaType.APPLICATION_JSON).content(registration))
				.andExpect(status().isConflict());
		mvc.perform(post("/auth/login").session(session).header("X-CSRF-TOKEN", csrf)
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"identifier":"%s","password":"%s"}
						""".formatted(email, password)))
				.andExpect(status().isOk()).andExpect(jsonPath("$.role").value("STUDENT"));
		mvc.perform(get("/bookings").session(session)).andExpect(status().isOk());
		mvc.perform(get("/proposals").session(session)).andExpect(status().isForbidden());
		mvc.perform(get("/auth/profile")).andExpect(status().isUnauthorized());
		mvc.perform(get("/auth/profile").session(session)).andExpect(status().isOk())
				.andExpect(jsonPath("$.firstName").value("Ana Maria"))
				.andExpect(jsonPath("$.lastName").value("Pop Test"))
				.andExpect(jsonPath("$.email").value(email))
				.andExpect(jsonPath("$.passwordHash").doesNotExist());
		String profileCsrf = JsonMapper.builder().build().readTree(mvc.perform(get("/auth/csrf").session(session))
				.andReturn().getResponse().getContentAsString()).get("token").asString();
		mvc.perform(put("/auth/profile").session(session).header("X-CSRF-TOKEN", profileCsrf)
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"firstName":"Ana","lastName":"Pop Test","faculty":"Automatică","email":"other@example.test"}
						"""))
				.andExpect(status().isOk()).andExpect(jsonPath("$.email").value(email));
		mvc.perform(get("/auth/profile").session(session)).andExpect(jsonPath("$.faculty").value("Automatică"));
		mvc.perform(get("/auth/session").session(session)).andExpect(jsonPath("$.name").value("Ana Pop Test"));
	}
}
