package com.cartati.issuer;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

/**
 * CFL-78: "@Transactional really works". Spring opens the transaction only when the call comes from ANOTHER
 * class. Called from its own class, a @Transactional method runs without any transaction, and nothing says so.
 * The operations that move money open theirs with a TransactionTemplate, which has no such trap.
 */
class TransactionalCallsTest {

    private static final ArchRule NEVER_CALLED_FROM_ITS_OWN_CLASS = methods()
            .that().areAnnotatedWith(Transactional.class)
            .or().areDeclaredInClassesThat().areAnnotatedWith(Transactional.class)
            .should(notBeCalledFromTheirOwnClass())
            .because("Spring would ignore @Transactional: use a TransactionTemplate, or move the method");

    @Test
    void no_transactional_method_is_called_from_its_own_class() {
        JavaClasses service = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.cartati.issuer");

        NEVER_CALLED_FROM_ITS_OWN_CLASS.check(service);
    }

    /** The rule itself: it must see the mistake, also inside a lambda and with the annotation on the class. */
    @Test
    void the_rule_sees_the_mistake() {
        assertThat(isBroken(DirectCall.class)).isTrue();
        assertThat(isBroken(CallInALambda.class)).isTrue();
        assertThat(isBroken(AnnotatedClass.class)).isTrue();
        assertThat(isBroken(NoInternalCall.class)).isFalse();
    }

    private static boolean isBroken(Class<?> example) {
        return NEVER_CALLED_FROM_ITS_OWN_CLASS.evaluate(new ClassFileImporter().importClasses(example)).hasViolation();
    }

    private static ArchCondition<JavaMethod> notBeCalledFromTheirOwnClass() {
        return new ArchCondition<>("not be called from their own class") {
            @Override
            public void check(JavaMethod method, ConditionEvents events) {
                method.getAccessesToSelf().stream()
                        .filter(access -> access.getOriginOwner().equals(method.getOwner()))
                        .forEach(access -> events.add(SimpleConditionEvent.violated(method, access.getDescription())));
            }
        };
    }

    // ── examples for the rule, never used by the service ────────────────────

    static class DirectCall {
        void pay() {
            debit();
        }

        @Transactional
        public void debit() {
            // nothing to do
        }
    }

    static class CallInALambda {
        Runnable pay() {
            return () -> debit();
        }

        @Transactional
        public void debit() {
            // nothing to do
        }
    }

    @Transactional
    static class AnnotatedClass {
        public void pay() {
            debit();
        }

        public void debit() {
            // nothing to do
        }
    }

    static class NoInternalCall {
        @Transactional
        public void debit() {
            // nothing to do
        }
    }
}
