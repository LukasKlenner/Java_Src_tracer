class Input {
    public static void main(String[] args) {
        int[] arr = null;
        int sum = 0;
        try {
            for (int i = arr.length; i > 0; i--) {
                sum += i;
            }
        } catch (NullPointerException e) {
        }
    }
}
