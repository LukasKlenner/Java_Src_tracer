// MutantBench programs/Bubble.java (main renamed to sort, returns the array instead of printing it; mutants are applied by import_mutantbench.py)

public class MBBubbleImpl
{

    /*@ normal_behavior
      @ requires -128 <= b && b <= 127 && -128 <= c && c <= 127 && -128 <= d && d <= 127 && -128 <= e && e <= 127 && -128 <= f && f <= 127;
      @ ensures \result.length == 5;
      @ ensures (\forall int i; 0 <= i && i < 4; \result[i] >= \result[i + 1]);
      @ ensures (\forall int j; 0 <= j && j < 5; (\num_of int i; 0 <= i && i < 5; \result[i] == \result[j]) == (b == \result[j] ? 1 : 0) + (c == \result[j] ? 1 : 0) + (d == \result[j] ? 1 : 0) + (e == \result[j] ? 1 : 0) + (f == \result[j] ? 1 : 0));
      @*/
    public static int[] sort(int b, int c, int d, int e, int f)
{	int i,j,xyz,y;int[]a=new int[5];
	a[0] = b;
	a[1] = c;
	a[2] = d;
	a[3] = e;
	a[4] = f;
	for(i=0;i<5;i++)
	{
		for(j=i+1;j<5;j++)
		{
			if(a[i]<a[j])
			{
				xyz=a[i];
				a[i]=a[j];
				a[j]=xyz;
		} }
	}
	return a;
}

}
