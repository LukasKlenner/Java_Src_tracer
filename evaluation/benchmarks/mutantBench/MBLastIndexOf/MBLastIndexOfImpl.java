// MutantBench programs/ArrayUtils.java (lastIndexOf(int[], int, int), method body verbatim; mutants are applied by import_mutantbench.py)

public class MBLastIndexOfImpl
{

    public static final int INDEX_NOT_FOUND = -1;

    /*@ normal_behavior
      @ ensures array == null ==> \result == -1;
      @ ensures array != null ==> -1 <= \result && \result < array.length;
      @ ensures array != null && \result >= 0 ==> \result <= startIndex && array[\result] == valueToFind;
      @ ensures array != null ==> (\forall int j; \result < j && j < array.length && j <= startIndex; array[j] != valueToFind);
      @*/
    public static int lastIndexOf(/*@ nullable @*/ int[] array, int valueToFind, int startIndex)
    {
        if (array == null) {
            return INDEX_NOT_FOUND;
        }
        if (startIndex < 0) {
            return INDEX_NOT_FOUND;
        } else if (startIndex >= array.length) {
            startIndex = array.length - 1;
        }
        for (int i = startIndex; i >= 0; i--) {
            if (valueToFind == array[i]) {
                return i;
            }
        }
        return INDEX_NOT_FOUND;
    }

}
