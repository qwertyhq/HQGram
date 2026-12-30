package com.radolyn.ayugram.ai;

enum Mascot {
    PLANET("planet"), ROBOT("robot"), CAT("cat"), GHOST("ghost"), OWL("owl"), CAPYBARA("capybara"), NONE("none");

    enum Pose { HELLO, THINK, HAPPY, SORRY }
    static final int HAPPY_MS=2500;
    final String id;

    Mascot(String id) { this.id=id; }

    static Mascot from(String id) {
        for (Mascot mascot:values()) if (mascot.id.equals(id)) return mascot;
        return PLANET;
    }

    static Pose pose(boolean working,boolean waiting,boolean failed,boolean stopped,long happyUntil,long now) {
        if (waiting || stopped) return Pose.HELLO;
        if (working) return Pose.THINK;
        if (failed) return Pose.SORRY;
        return now<happyUntil?Pose.HAPPY:Pose.HELLO;
    }
}
