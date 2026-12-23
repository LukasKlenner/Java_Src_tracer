class Input {
    public static void main(String[] args) {
        int i = 0;
        while (i < 2) {
            do {
                i++;
                if (i == 1) {
                    break;
                }
            } while (i < 2);
        }
    }
}
