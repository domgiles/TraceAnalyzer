package com.dom.traceanalyzer.kernel;

import java.util.ArrayList;
import java.util.List;

/** An execution plan with what really happened at each step, added up over every time the trace reported it. */
public final class Plan {
    public static final class Step {
        public final int id, parent, depth;
        public final long object;
        public final String operation;
        /** Inclusive of the steps below, as Oracle writes them. Time is microseconds; cost and card are the optimiser's, or -1. */
        public long rows, query, disk, writes, time;
        public final long cost, card;

        Step(int id, int parent, int depth, long object, String operation, long cost, long card) {
            this.id = id;
            this.parent = parent;
            this.depth = depth;
            this.object = object;
            this.operation = operation;
            this.cost = cost;
            this.card = card;
        }

        Step copy() {
            Step step = new Step(id, parent, depth, object, operation, cost, card);
            step.add(this);
            return step;
        }

        void add(Step other) {
            rows += other.rows;
            query += other.query;
            disk += other.disk;
            writes += other.writes;
            time += other.time;
        }
    }

    public final List<Step> steps = new ArrayList<>();
    /** How many times the trace reported this plan. */
    public long reported = 1;

    Plan copy() {
        Plan plan = new Plan();
        plan.reported = reported;
        for (Step step : steps) plan.steps.add(step.copy());
        return plan;
    }

    boolean sameShape(Plan other) {
        if (steps.size() != other.steps.size()) return false;
        for (int i = 0; i < steps.size(); i++) {
            Step a = steps.get(i), b = other.steps.get(i);
            if (a.id != b.id || a.parent != b.parent || a.object != b.object || !a.operation.equals(b.operation)) return false;
        }
        return true;
    }

    void add(Plan other) {
        reported += other.reported;
        for (int i = 0; i < steps.size(); i++) steps.get(i).add(other.steps.get(i));
    }
}
