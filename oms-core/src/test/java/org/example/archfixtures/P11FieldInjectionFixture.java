package org.example.archfixtures;

import org.springframework.beans.factory.annotation.Autowired;

/** SPEC-0109 fixture: field injection (P-11). */
public class P11FieldInjectionFixture {

    @Autowired
    Object collaborator;
}
