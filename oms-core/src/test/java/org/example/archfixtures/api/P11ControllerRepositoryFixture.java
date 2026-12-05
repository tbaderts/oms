package org.example.archfixtures.api;

import org.example.oms.repository.OrderRepository;
import org.springframework.web.bind.annotation.RestController;

/** SPEC-0109 fixture: a controller that uses a repository (P-11). Outside the scanned packages. */
@RestController
public class P11ControllerRepositoryFixture {

    OrderRepository orderRepository;
}
