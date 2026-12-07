package com.donatodev.bcm_backend.security;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

import com.donatodev.bcm_backend.exception.FeatureNotAvailableException;

/** The gate's own decisions, without a Spring context. */
class ExperimentalAiGateUnitTest {

    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    static class PlainController {
        public void plain() { /* an endpoint that is not experimental */ }

        @ExperimentalAi
        public void hidden() { /* an experimental endpoint */ }
    }

    @ExperimentalAi
    static class HiddenController {
        public void any() { /* every endpoint of an experimental controller */ }
    }

    private static HandlerMethod handler(Object bean, String name) throws NoSuchMethodException {
        return new HandlerMethod(bean, bean.getClass().getMethod(name));
    }

    @Test
    @DisplayName("switched on, every endpoint passes, experimental ones too")
    void enabledLetsEverythingThrough() throws Exception {
        ExperimentalAiGate gate = new ExperimentalAiGate(true);

        assertTrue(gate.preHandle(request, response, handler(new PlainController(), "hidden")));
    }

    @Test
    @DisplayName("a request that reaches no controller method (a static resource) passes")
    void nonControllerHandlerPasses() {
        ExperimentalAiGate gate = new ExperimentalAiGate(false);

        assertTrue(gate.preHandle(request, response, new Object()));
    }

    @Test
    @DisplayName("switched off, an ordinary endpoint still passes")
    void ordinaryEndpointPasses() throws Exception {
        ExperimentalAiGate gate = new ExperimentalAiGate(false);

        assertTrue(gate.preHandle(request, response, handler(new PlainController(), "plain")));
    }

    @Test
    @DisplayName("switched off, a marked method or a marked controller is stopped")
    void markedEndpointsAreStopped() throws Exception {
        ExperimentalAiGate gate = new ExperimentalAiGate(false);
        HandlerMethod method = handler(new PlainController(), "hidden");
        HandlerMethod controller = handler(new HiddenController(), "any");

        assertThrows(FeatureNotAvailableException.class, () -> gate.preHandle(request, response, method));
        assertThrows(FeatureNotAvailableException.class, () -> gate.preHandle(request, response, controller));
    }
}
