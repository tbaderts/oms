package org.omslab.simulator.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.omslab.common.model.simulator.VenueInstruction;
import org.omslab.simulator.engine.ExchangeEngine;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** SPEC-0200 AC-6: what the control API takes and what it refuses. */
class VenueInstructionControllerTest {

    private static final String PATH = "/api/simulator/instructions";
    private static final String ORDER = "\"sessionId\":\"S1\",\"clOrdId\":\"C1\"";

    private final ExchangeEngine engine = mock(ExchangeEngine.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new VenueInstructionController(engine))
            .setControllerAdvice(new VenueInstructionExceptionHandler())
            .build();

    @ParameterizedTest
    @ValueSource(strings = {
        "\"rejectReason\":\"no capacity\"",
        "\"rejectReason\":\"no capacity\",\"delayMs\":1000",
        "\"fillQty\":0",
        "\"fillQty\":0.00000001",
        "\"fillQty\":100.000000000",
        "\"fillQty\":100,\"cancelRest\":true,\"delayMs\":60000",
        "\"delayMs\":1",
        "\"fault\":\"LOSE_FILL\"",
        "\"fault\":\"LOSE_ACCEPT\",\"fillQty\":0",
        "\"fault\":\"REPEAT_ANSWERS\",\"rejectReason\":\"no capacity\"",
        "\"fault\":\"REPEAT_ANSWERS\",\"fillQty\":100,\"cancelRest\":true",
        "\"fault\":\"CORRECT_FILL\",\"correctedQty\":200,\"fillQty\":100,\"delayMs\":5"
    })
    void takesAnInstructionTheVenueCanFollow(String actions) throws Exception {
        when(engine.instruct(any())).thenReturn(true);

        send("{" + ORDER + "," + actions + "}").andExpect(status().isNoContent()).andExpect(content().string(""));
    }

    @Test
    void handsEveryFieldToTheEngine() throws Exception {
        when(engine.instruct(any())).thenReturn(true);

        send("{" + ORDER + ",\"fillQty\":100,\"cancelRest\":true,\"delayMs\":5}");

        ArgumentCaptor<VenueInstruction> taken = ArgumentCaptor.forClass(VenueInstruction.class);
        verify(engine).instruct(taken.capture());
        assertEquals(new VenueInstruction("S1", "C1").fillQty(new BigDecimal("100")).cancelRest(true).delayMs(5L), taken.getValue());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "{}                                                                | sessionId",
        "{\"sessionId\":\"S1\",\"delayMs\":1}                              | clOrdId",
        "{\"sessionId\":\"\",\"clOrdId\":\"C1\",\"delayMs\":1}             | sessionId",
        "{\"sessionId\":\"S1\",\"clOrdId\":\"C1\",\"fillQty\":-1}          | fillQty",
        "{\"sessionId\":\"S1\",\"clOrdId\":\"C1\",\"fillQty\":1e999999}    | fillQty",
        "{\"sessionId\":\"S1\",\"clOrdId\":\"C1\",\"delayMs\":60001}       | delayMs",
        "{\"sessionId\":\"S1\",\"clOrdId\":\"C1\",\"delayMs\":-1}          | delayMs",
        "{\"sessionId\":\"S1\",\"clOrdId\":\"C1\",\"fault\":\"CORRECT_FILL\",\"correctedQty\":0} | correctedQty",
        "{\"sessionId\":\"S1\",\"clOrdId\":\"C1\",\"rejectReason\":\"\"}   | rejectReason",
        "{\"sessionId\":\"S1\",\"clOrdId\":\"C1\",\"rejectReason\":\"a\\nb\"} | rejectReason"
    })
    void refusesAFieldOutsideTheContract(String body, String field) throws Exception {
        refused(body, "validation-failed").andExpect(jsonPath("$.errors." + field).exists());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "`\"cancelRest\":false`                            | One of rejectReason, fillQty, fault and delayMs",
        "`\"delayMs\":0`                                   | One of rejectReason, fillQty, fault and delayMs",
        "`\"rejectReason\":\"no\",\"fillQty\":1`           | rejectReason goes with",
        "`\"rejectReason\":\"no\",\"cancelRest\":true`     | rejectReason goes with",
        "`\"cancelRest\":true`                             | cancelRest needs fillQty",
        "`\"fillQty\":0.000000001`                         | more than 8 decimals",
        "`\"fillQty\":1e-999999`                           | more than 8 decimals",
        "`\"fault\":\"LOSE_FILL\",\"rejectReason\":\"no\"`  | rejectReason goes with no fault but",
        "`\"fault\":\"LOSE_FILL\",\"fillQty\":1,\"cancelRest\":true` | cancelRest goes with no fault but",
        "`\"fault\":\"LOSE_FILL\",\"fillQty\":0`            | LOSE_FILL needs a fillQty above 0",
        "`\"fault\":\"FILL_BEFORE_ACCEPT\",\"fillQty\":0`   | FILL_BEFORE_ACCEPT needs a fillQty above 0",
        "`\"fault\":\"BUST_FILL\",\"fillQty\":0`            | BUST_FILL needs a fillQty above 0",
        "`\"fault\":\"CORRECT_FILL\",\"fillQty\":0,\"correctedQty\":1` | CORRECT_FILL needs a fillQty above 0",
        "`\"fault\":\"OVERFILL\",\"fillQty\":1`             | OVERFILL goes without fillQty",
        "`\"fault\":\"CORRECT_FILL\"`                       | CORRECT_FILL needs correctedQty",
        "`\"fillQty\":1,\"correctedQty\":1`                | CORRECT_FILL needs correctedQty",
        "`\"fault\":\"CORRECT_FILL\",\"correctedQty\":0.000000001` | correctedQty has more than 8 decimals"
    })
    void refusesAnInstructionTheVenueCouldNotFollow(String actions, String detail) throws Exception {
        refused("{" + ORDER + "," + actions + "}", "bad-request").andExpect(jsonPath("$.detail", Matchers.containsString(detail)));
    }

    @Test
    void refusesABodyThatIsNotReadable() throws Exception {
        refused("{", "bad-request");
        refused("{" + ORDER + ",\"fillQty\":\"many\"}", "bad-request");
        refused("{" + ORDER + ",\"fault\":\"EXPLODE\"}", "bad-request");
    }

    @Test
    void answers409WhenTheVenueHasTheOrder() throws Exception {
        when(engine.instruct(any())).thenReturn(false);

        send("{" + ORDER + ",\"fillQty\":1}")
                .andExpect(status().isConflict())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("urn:oms:error:order-already-received"));
    }

    @Test
    void answers500WhenTheEngineDoesNotAnswer() throws Exception {
        when(engine.instruct(any())).thenThrow(new IllegalStateException("The engine did not answer"));

        send("{" + ORDER + ",\"fillQty\":1}")
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("urn:oms:error:internal"));
    }

    @Test
    void listsTheUnusedInstructions() throws Exception {
        when(engine.pendingInstructions()).thenReturn(List.of(new VenueInstruction("S1", "C1").delayMs(5L)));

        mvc.perform(get(PATH)).andExpect(status().isOk()).andExpect(content().json("[{" + ORDER + ",\"delayMs\":5}]"));
    }

    /** AC-7: the API has no login, so only a clear "true" turns it on. */
    @ParameterizedTest
    @CsvSource({"true, true", "TRUE, true", "false, false", "off, false", "0, false", "'', false"})
    void onlyTrueTurnsTheApiOn(String setting, boolean on) {
        new ApplicationContextRunner()
                .withBean(ExchangeEngine.class, () -> engine)
                .withUserConfiguration(VenueInstructionController.class)
                .withPropertyValues("simulator.control-api.enabled=" + setting)
                .run(context -> assertEquals(on, context.containsBean("venueInstructionController")));
    }

    private ResultActions refused(String body, String type) throws Exception {
        ResultActions answer = send(body)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("urn:oms:error:" + type));
        verify(engine, never()).instruct(any());
        return answer;
    }

    private ResultActions send(String body) throws Exception {
        return mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
