package org.example.archfixtures;

import org.springframework.beans.factory.annotation.Autowired;

/** SPEC-0109 fixture: setter injection (P-11). */
public class P11SetterInjectionFixture {

    private Object collaborator;

    @Autowired
    public void setCollaborator(Object collaborator) {
        this.collaborator = collaborator;
    }

    public Object collaborator() {
        return collaborator;
    }
}
